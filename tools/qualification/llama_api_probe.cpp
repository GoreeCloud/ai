#include "llama.h"
#include "approved_model_file.h"
#include <array>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <memory>
#include <string>
#include <vector>
int main(int argc, char **argv) {
    const bool inherited_model = argc == 2 && std::strcmp(argv[1], "--model-fd-stdin") == 0;
    const bool stdin_prompt = inherited_model ||
        (argc == 2 && std::strcmp(argv[1], "--prompt-stdin") == 0);
    std::unique_ptr<std::FILE, decltype(&std::fclose)> model_file(
        inherited_model ? duplicate_qualification_model_file(3) : nullptr, std::fclose);
    if (inherited_model && !model_file) return 14;
    const bool stdin_history = argc == 2 && std::strcmp(argv[1], "--history-stdin") == 0;
    if (argc != 1 && !stdin_prompt && !stdin_history) return 12;
    std::vector<std::string> history;
    std::array<char,513> user{};
    size_t user_size = 0;
    if (stdin_prompt) {
        user_size = std::fread(user.data(), 1, user.size(), stdin);
        if (!user_size || user_size > 512 || std::ferror(stdin)) return 13;
        for (size_t i = 0; i < user_size; ++i) {
            unsigned char c = static_cast<unsigned char>(user[i]);
            if ((c < 32 && c != '\n' && c != '\t') || c == 127) return 13;
        }
    }
    if (stdin_history) {
        std::array<unsigned char,2049> frame{};
        size_t size = std::fread(frame.data(), 1, frame.size(), stdin);
        if (size < 4 || size > 2048 || std::ferror(stdin)) return 13;
        const unsigned count = frame[0];
        if (count != 1 && count != 3 && count != 5) return 13;
        size_t pos = 1, total = 0;
        for (unsigned i=0; i<count; ++i) {
            if (size-pos < 2) return 13;
            size_t len = size_t(frame[pos])*256 + frame[pos+1]; pos += 2;
            if (!len || len>512 || len>size-pos || total+len>1024) return 13;
            for (size_t j=0; j<len; ++j) {
                unsigned char c=frame[pos+j];
                if ((c<32 && c!='\n' && c!='\t') || c==127) return 13;
            }
            history.emplace_back(reinterpret_cast<const char*>(frame.data()+pos),len);
            pos += len; total += len;
        }
        if (pos!=size) return 13;
    }
    llama_backend_init();
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
        inherited_model ? llama_model_load_from_file_ptr(model_file.get(), mp)
                        : llama_model_load_from_file("/model.gguf", mp),
        llama_model_free);
    if (!model || llama_model_has_encoder(model.get())) return 1;
    const auto *vocab = llama_model_get_vocab(model.get());
    if (!vocab) return 2;
    const char *prompt = "<|im_start|>user\nWhat is two plus two? Reply with only the digit.<|im_end|>\n<|im_start|>assistant\n";
    std::array<llama_token,128> input{};
    int n = 0;
    if (!stdin_prompt && !stdin_history) {
        n = llama_tokenize(vocab,prompt,std::strlen(prompt),input.data(),input.size(),false,true);
    } else {
        // Only our template markers are parsed as special tokens, not user text.
        const char *prefix = "<|im_start|>user\n";
        const char *suffix = "<|im_end|>\n<|im_start|>assistant\n";
        auto append = [&](const char *text, size_t length, bool special) {
            const int available = static_cast<int>(input.size()) - n;
            if (available <= 0) return false;
            const int count = llama_tokenize(vocab, text, length, input.data()+n, available, false, special);
            if (count <= 0 || count > available) return false;
            n += count;
            return true;
        };
        if (stdin_prompt) {
            if (!append(prefix,std::strlen(prefix),true) ||
                !append(user.data(),user_size,false) ||
                !append(suffix,std::strlen(suffix),true)) return 3;
        } else {
            const char *assistant = "<|im_start|>assistant\n";
            const char *end = "<|im_end|>\n";
            for (size_t i=0; i<history.size(); ++i) {
                const char *role = i%2 ? assistant : prefix;
                if (!append(role,std::strlen(role),true) ||
                    !append(history[i].data(),history[i].size(),false) ||
                    !append(end,std::strlen(end),true)) return 3;
            }
            if (!append(assistant,std::strlen(assistant),true)) return 3;
        }
    }
    if (n<=0 || n>int(input.size())) return 3;
    auto cp = llama_context_default_params();
    cp.n_ctx=256; cp.n_batch=128; cp.n_ubatch=128;
    cp.n_threads=2; cp.n_threads_batch=2; cp.n_seq_max=1;
    std::unique_ptr<llama_context,decltype(&llama_free)> ctx(llama_init_from_model(model.get(),cp),llama_free);
    if (!ctx) return 4;
    std::unique_ptr<llama_batch_ext,decltype(&llama_batch_ext_free)> batch(llama_batch_ext_init(ctx.get()),llama_batch_ext_free);
    std::unique_ptr<llama_sampler,decltype(&llama_sampler_free)> sampler(llama_sampler_init_greedy(),llama_sampler_free);
    if (!batch || !sampler) return 5;
    auto evaluate=[&](const llama_token *tokens,int count,llama_pos offset) {
        llama_batch_ext_clear(batch.get());
        for(int i=0;i<count;++i) {
            int idx=llama_batch_ext_add_token(batch.get(),0,tokens[i]);
            llama_pos pos=offset+i;
            if(idx<0 || !llama_batch_ext_set_pos(batch.get(),idx,&pos)) return false;
        }
        return llama_batch_ext_set_output_logits(batch.get(),count-1,true) &&
               llama_process(ctx.get(),LLAMA_PROCESS_TYPE_DECODE,batch.get())==0;
    };
    const auto start=std::chrono::steady_clock::now();
    if(!evaluate(input.data(),n,0)) return 6;
    int generated=0, bytes=0;
    bool eos=false;
    const int limit = (stdin_prompt || stdin_history) ? 64 : 32;
    for(int i=0;i<limit;++i) {
        llama_token id=llama_sampler_sample(sampler.get(),ctx.get(),-1);
        if(llama_vocab_is_eog(vocab,id)) { eos=true; break; }
        std::array<char,1024> piece{};
        int size=llama_token_to_piece(vocab,id,piece.data(),piece.size(),0,false);
        if(size<0 || size>int(piece.size())) return 7;
        if(size>0 && std::fwrite(piece.data(),1,size,stdout)!=size) return 8;
        std::fflush(stdout);
        ++generated; bytes+=size;
        if(i<limit-1 && !evaluate(&id,1,n+i)) return 9;
    }
    const double elapsed=std::chrono::duration<double>(std::chrono::steady_clock::now()-start).count();
    if(generated<1 || bytes<1) return 10;
    std::fprintf(stderr,"LLAMA_GENERATION_PASS prompt_tokens=%d output_tokens=%d output_bytes=%d eos=%d elapsed=%.3f\n",n,generated,bytes,int(eos),elapsed);
    sampler.reset(); batch.reset(); ctx.reset(); model.reset(); llama_backend_free();
    return eos ? 0 : 11;
}

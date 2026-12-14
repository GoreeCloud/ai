#include "llama.h"
#include <array>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <memory>
int main() {
    llama_backend_init();
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
        llama_model_load_from_file("/model.gguf", mp), llama_model_free);
    if (!model || llama_model_has_encoder(model.get())) return 1;
    const auto *vocab = llama_model_get_vocab(model.get());
    if (!vocab) return 2;
    const char *prompt = "<|im_start|>user\nWhat is two plus two? Answer briefly.<|im_end|>\n<|im_start|>assistant\n";
    std::array<llama_token,128> input{};
    int n = llama_tokenize(vocab,prompt,std::strlen(prompt),input.data(),input.size(),false,true);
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
    std::puts("GENERATION_BEGIN");
    for(int i=0;i<32;++i) {
        llama_token id=llama_sampler_sample(sampler.get(),ctx.get(),-1);
        if(llama_vocab_is_eog(vocab,id)) { eos=true; break; }
        std::array<char,1024> piece{};
        int size=llama_token_to_piece(vocab,id,piece.data(),piece.size(),0,false);
        if(size<0 || size>int(piece.size())) return 7;
        if(size>0 && std::fwrite(piece.data(),1,size,stdout)!=size) return 8;
        std::fflush(stdout);
        ++generated; bytes+=size;
        if(i<31 && !evaluate(&id,1,n+i)) return 9;
    }
    const double elapsed=std::chrono::duration<double>(std::chrono::steady_clock::now()-start).count();
    std::printf("\nGENERATION_END\n");
    if(generated<1 || bytes<1) return 10;
    std::printf("LLAMA_GENERATION_PASS prompt_tokens=%d output_tokens=%d output_bytes=%d eos=%d elapsed=%.3f\n",n,generated,bytes,int(eos),elapsed);
    sampler.reset(); batch.reset(); ctx.reset(); model.reset(); llama_backend_free();
    return 0;
}

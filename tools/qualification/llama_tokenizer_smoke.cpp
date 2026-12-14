#include "llama.h"
#include <cstdio>
#include <cstring>
#include <memory>
#include <array>
int main() {
    llama_backend_init();
    auto params = llama_model_default_params();
    params.vocab_only = true;
    params.n_gpu_layers = 0;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
        llama_model_load_from_file("/src/models/ggml-vocab-llama-spm.gguf",params),llama_model_free);
    if (!model) return 1;
    auto *vocab = llama_model_get_vocab(model.get());
    if (!vocab) return 2;
    const char *input = "GoreeCloud AI local test";
    std::array<llama_token,128> tokens{};
    int n = llama_tokenize(vocab,input,std::strlen(input),tokens.data(),tokens.size(),false,false);
    if (n<=0 || n>int(tokens.size())) return 3;
    std::array<char,1024> output{};
    int count = llama_detokenize(vocab,tokens.data(),n,output.data(),output.size(),true,false);
    if (count<0 || count!=int(std::strlen(input)) || std::memcmp(output.data(),input,count)!=0) return 4;
    std::printf("LLAMA_VOCAB_ROUNDTRIP_PASS tokens=%d bytes=%d\n",n,count);
    model.reset();
    llama_backend_free();
    return 0;
}

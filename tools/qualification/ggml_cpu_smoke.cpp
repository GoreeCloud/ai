#include "ggml.h"
#include "ggml-cpu.h"
#include <cmath>
#include <cstdio>
int main() {
    ggml_init_params p = {};
    p.mem_size = 16 * 1024 * 1024;
    ggml_context *ctx = ggml_init(p);
    if (!ctx) return 1;
    ggml_tensor *a = ggml_new_tensor_1d(ctx, GGML_TYPE_F32, 3);
    ggml_tensor *b = ggml_new_tensor_1d(ctx, GGML_TYPE_F32, 3);
    for (int i=0; i<3; ++i) {
        ggml_set_f32_1d(a,i,float(i+1));
        ggml_set_f32_1d(b,i,float(i+4));
    }
    ggml_tensor *c = ggml_add(ctx,a,b);
    ggml_cgraph *g = ggml_new_graph(ctx);
    ggml_build_forward_expand(g,c);
    auto rc = ggml_graph_compute_with_ctx(ctx,g,1);
    bool ok = rc==GGML_STATUS_SUCCESS;
    for(int i=0;i<3;i++) ok = ok && std::fabs(ggml_get_f32_1d(c,i)-float(5+2*i))<1e-6f;
    if(ok) std::printf("GGML_CPU_SMOKE_PASS: [5, 7, 9]\\n");
    ggml_free(ctx);
    return ok?0:2;
}

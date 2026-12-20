package com.goreecloud.ai.preview;

import static org.junit.Assert.*;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public final class OpenRouterReplyRuntimeTest {
    private static final String MODEL = "example/test-model";
    private static final String PREFIX = "data: {\"id\":\"fixture\",\"model\":\"example/test-model\",\"choices\":[{\"index\":0,\"delta\":";
    private static final String START = frame("{\"role\":\"assistant\",\"content\":\"\"}", "null");
    private static final String TEXT = frame("{\"content\":\"Synthetic reply\"}", "null");
    private static final String STOP = frame("{}", "\"stop\"");
    private static final String DONE = "data: [DONE]\n\n";
    private static final String USAGE = "data: {\"model\":\"example/test-model\",\"choices\":[],\"usage\":{\"completion_tokens\":2}}\n\n";

    private static String frame(String delta, String reason) {
        return PREFIX + delta + ",\"finish_reason\":" + reason + "}]}\n\n";
    }

    @Test public void textOnlyStreamRequiresSelectedModelAndCompleteStop() {
        List<String> output = new ArrayList<>();
        assertEquals(LocalGatewayReply.Result.COMPLETE,
                read(": OPENROUTER PROCESSING\n\n"+START+TEXT+STOP+USAGE+DONE, output));
        assertEquals(List.of("Synthetic reply"), output);
        assertEquals(LocalGatewayReply.Result.INCOMPLETE, read(TEXT+DONE, new ArrayList<>()));
        assertEquals(LocalGatewayReply.Result.INCOMPLETE, read(TEXT+STOP, new ArrayList<>()));
        assertEquals(LocalGatewayReply.Result.STOPPED,
                OpenRouterReply.read(new StringReader(TEXT+STOP+DONE), MODEL, () -> true, text -> { fail(); return true; }));
        for (String bad : new String[]{
                TEXT.replace(MODEL, "other/model"), TEXT.replace("\"index\":0", "\"index\":1"),
                TEXT.replace("\"index\":0", "\"index\":0,\"index\":0"),
                frame("{\"tool_calls\":[]}", "null"), frame("{\"reasoning\":\"private\"}", "null"),
                frame("{}", "\"length\""), frame("{}", "\"error\""), frame("{}", "\"content_filter\""),
                "data: {\"model\":\"example/test-model\",\"error\":{\"message\":\"Synthetic error\"},\"choices\":[]}\n\n",
                USAGE+TEXT, STOP+TEXT, STOP+USAGE+USAGE, "data: {not-json}\n\n"}) {
            assertEquals(LocalGatewayReply.Result.INVALID_REPLY, read(bad+DONE, new ArrayList<>()));
        }
    }

    private static LocalGatewayReply.Result read(String source, List<String> out) {
        return OpenRouterReply.read(new StringReader(source), MODEL, () -> false, out::add);
    }
}

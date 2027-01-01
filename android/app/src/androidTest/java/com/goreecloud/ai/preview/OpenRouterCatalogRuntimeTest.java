package com.goreecloud.ai.preview;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.StringReader;
import java.util.List;

public final class OpenRouterCatalogRuntimeTest {
    private static String row(String id, String input, String output, String prices) {
        return "{\"id\":\""+id+"\",\"context_length\":8192,\"architecture\":{\"input_modalities\":[\""+input+"\"],\"output_modalities\":[\""+output+"\"]},\"pricing\":"+prices+"}";
    }
    private static List<OpenRouterCatalog.Model> parse(String body) throws Exception {
        return OpenRouterCatalog.parse(new StringReader(body));
    }
    @Test public void modelCatalogFixturesAreBoundedAndNeverAuthorizeRoutes() throws Exception {
        String valid = row("example/test-model","text","text","{\"prompt\":\"0.000003\",\"completion\":\"0.000012\"}");
        String free = row("example/other-model","text","text","{\"prompt\":\"0\",\"completion\":\"-1\"}");
        List<OpenRouterCatalog.Model> result = parse("{\"data\":["+valid+","+free+","+
                row("openrouter/auto","text","text","null")+","+
                row("example/model:free","text","text","null")+","+
                row("example/image","text","image","null")+"]}");
        assertEquals(2,result.size());
        assertEquals("example/other-model",result.get(0).id);
        assertEquals("0",result.get(0).promptPerMillion);
        assertNull(result.get(0).completionPerMillion);
        assertEquals("example/test-model",result.get(1).id);
        assertEquals(8192L,result.get(1).context);
        assertEquals("3",result.get(1).promptPerMillion);
        assertEquals("12",result.get(1).completionPerMillion);
        assertThrows(UnsupportedOperationException.class, () -> result.clear());
        assertThrows(java.io.IOException.class, () -> parse("{\"data\":["+valid+","+valid+"]}"));
        assertThrows(java.io.IOException.class, () -> parse("{\"data\":[],\"data\":[]}"));
        assertThrows(Exception.class, () -> parse("{\"data\":["+valid));
        assertThrows(java.io.IOException.class, () -> parse("{\"data\":["+
                (row("openrouter/auto","text","text","null")+",").repeat(1000)+valid+"]}"));
        assertTrue(parse("{\"data\":[]}").isEmpty());
    }
}

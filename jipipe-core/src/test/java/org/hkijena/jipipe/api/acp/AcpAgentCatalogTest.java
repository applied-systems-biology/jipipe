package org.hkijena.jipipe.api.acp;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AcpAgentCatalogTest {
    private static final String JSON = """
        {"version":"1","agents":[
          {"id":"amp-acp","name":"Amp","version":"0.13.0","description":"ACP wrapper for Amp",
           "distribution":{"binary":{"linux-x86_64":{"archive":"https://example.com/amp.tar.gz","cmd":"./amp-acp","sha256":"abc"}}}},
          {"id":"agoragentic-acp","name":"Agoragentic","version":"1.3.0","description":"x",
           "distribution":{"npx":{"package":"agoragentic-mcp@1.3.0","args":["--acp"]}}}
        ],"extensions":{}}
        """;

    @Test
    void parsesBinaryAndNpxAgents() {
        var list = AcpAgentCatalog.parse(JSON);
        assertEquals(2, list.size());
        assertEquals("binary", list.get(0).distributionKind());
        assertEquals("linux-x86_64", list.get(0).distribution("binary").platforms().keySet().iterator().next());
        assertEquals("npx", list.get(1).distributionKind());
        assertEquals("agoragentic-mcp@1.3.0", list.get(1).distribution("npx").packageName());
    }
}

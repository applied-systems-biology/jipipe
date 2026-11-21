package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Pins the {@link AcpMcpServerConfig} factories: they return the SDK's
 * {@code McpServer} values, a null/blank bearer token is omitted (no empty
 * Authorization header), and null stdio args normalize to an empty list.
 */
class AcpMcpServerConfigTest {

    @Test
    void httpOmitsBlankBearerAndSendsSetToken() {
        AcpSchema.McpServer noToken = AcpMcpServerConfig.http("jipipe", "http://127.0.0.1:8781/mcp", null);
        assertInstanceOf(AcpSchema.McpServerHttp.class, noToken);
        AcpSchema.McpServerHttp noTokenHttp = (AcpSchema.McpServerHttp) noToken;
        assertEquals(List.of(), noTokenHttp.headers());
        assertEquals("jipipe", noTokenHttp.name());

        AcpSchema.McpServer blank = AcpMcpServerConfig.http("jipipe", "http://127.0.0.1:8781/mcp", "   ");
        assertEquals(List.of(), ((AcpSchema.McpServerHttp) blank).headers());

        AcpSchema.McpServer token = AcpMcpServerConfig.http("jipipe", "http://127.0.0.1:8781/mcp", "abc");
        List<AcpSchema.HttpHeader> headers = ((AcpSchema.McpServerHttp) token).headers();
        assertEquals(1, headers.size());
        assertEquals("Authorization", headers.get(0).name());
        assertEquals("Bearer abc", headers.get(0).value());
    }

    @Test
    void stdioNormalizesNullArgs() {
        AcpSchema.McpServer server = AcpMcpServerConfig.stdio("proxy", "/opt/proxy", null);
        assertInstanceOf(AcpSchema.McpServerStdio.class, server);
        AcpSchema.McpServerStdio stdio = (AcpSchema.McpServerStdio) server;
        assertEquals("/opt/proxy", stdio.command());
        assertEquals(List.of(), stdio.args());
        assertEquals(List.of(), stdio.env());
        assertEquals("proxy", stdio.name());
    }
}

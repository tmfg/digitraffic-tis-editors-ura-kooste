package fi.digitraffic.ura.kooste.vaco;

import io.quarkus.oidc.client.Tokens;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AuthoritiesDownloadServiceTest {

    private final Logger serviceLogger = Logger.getLogger(AuthoritiesDownloadService.class.getName());
    private final List<String> warnings = new ArrayList<>();
    private final Handler warningCollector = new Handler() {
        @Override
        public void publish(LogRecord logRecord) {
            if (logRecord.getLevel().intValue() >= Level.WARNING.intValue()) {
                warnings.add(logRecord.getMessage());
            }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    @BeforeEach
    void collectWarnings() {
        serviceLogger.addHandler(warningCollector);
    }

    @AfterEach
    void stopCollectingWarnings() {
        serviceLogger.removeHandler(warningCollector);
    }

    @Test
    void resolvesAuthoritiesEndpointCorrectly() {
        AuthoritiesDownloadService service = new AuthoritiesDownloadService(
            "https://vaco.example.com",
            null // tokens not needed for URI resolution test
        );
        assertThat(
            service.resolveAuthoritiesUri().toString(),
            is(equalTo("https://vaco.example.com/api/exports/netex/authorities"))
        );
    }
    
    @Test
    void returnsNullWhenTokenFails() {
        Tokens tokens = mock(Tokens.class);
        when(tokens.getAccessToken()).thenThrow(new RuntimeException("token refresh failed"));

        AuthoritiesDownloadService service = new AuthoritiesDownloadService(
            "https://vaco.example.com",
            tokens
        );

        assertThat(service.fetchAuthoritiesXml(), is(nullValue()));
        assertThat(warnings, contains(containsString("[AUTHORITIES_FETCH_FAILED] Failed to download authorities.xml")));
    }
}

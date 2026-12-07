package com.kavach.desktop;

import com.kavach.auth.AuthService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DesktopIntegrationTest {

    private final BrowserOpener browser = mock(BrowserOpener.class);
    private final MockEnvironment env = new MockEnvironment();

    private DesktopIntegration integration(boolean enabled) {
        return new DesktopIntegration(browser, mock(AuthService.class),
                mock(ConfigurableApplicationContext.class), env, enabled, "", "");
    }

    private static WebServerInitializedEvent serverStartedOn(int port) {
        WebServer server = mock(WebServer.class);
        when(server.getPort()).thenReturn(port);
        WebServerInitializedEvent event = mock(WebServerInitializedEvent.class);
        when(event.getWebServer()).thenReturn(server);
        return event;
    }

    @Test
    void urlStaysHttpsAfterTheSslPropertiesAreCleared() {
        env.setProperty("server.ssl.enabled", "true");
        DesktopIntegration desktop = integration(true);

        desktop.onWebServerInitialized(serverStartedOn(8090));
        // SslPropertyCleaner removes server.ssl.enabled on ApplicationReadyEvent, which can run
        // before onReady and certainly runs before any later tray "Open Kavach" click.
        env.setProperty("server.ssl.enabled", "false");

        assertThat(desktop.url()).isEqualTo("https://127.0.0.1:8090");
    }

    @Test
    void urlIsHttpWithoutSsl() {
        DesktopIntegration desktop = integration(true);
        desktop.onWebServerInitialized(serverStartedOn(8080));
        assertThat(desktop.url()).isEqualTo("http://127.0.0.1:8080");
    }

    @Test
    void disabledDoesNothingOnReady() {
        DesktopIntegration desktop = integration(false);
        desktop.onWebServerInitialized(serverStartedOn(8080));

        desktop.onReady(null);

        verifyNoInteractions(browser);
    }

    @Test
    void nothingHappensBeforeTheServerHasStarted() {
        DesktopIntegration desktop = integration(true);

        desktop.onReady(null);

        verifyNoInteractions(browser);
        assertThat(desktop.url()).isNull();
    }
}

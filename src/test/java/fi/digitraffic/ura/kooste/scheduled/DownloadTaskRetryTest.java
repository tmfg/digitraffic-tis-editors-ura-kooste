package fi.digitraffic.ura.kooste.scheduled;

import fi.digitraffic.ura.kooste.publications.PublicationsService;
import fi.digitraffic.ura.kooste.publications.model.Publisher;
import fi.digitraffic.ura.kooste.vaco.AuthoritiesDownloadService;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Runs {@link DownloadTask} as a CDI bean, so that the fault tolerance interceptor is active.
 * The test configuration sets the retry delay to zero.
 */
@QuarkusTest
class DownloadTaskRetryTest {

    private static final String GEOJSON_URL_PROPERTY = "kooste.tasks.download.url.peti.geojson";
    private static final List<String> URL_PROPERTIES = List.of(
        "kooste.tasks.download.url.peti.all",
        "kooste.tasks.download.url.peti.rail",
        GEOJSON_URL_PROPERTY);

    @Inject
    DownloadTask task;

    @InjectMock
    PublicationsService publicationsService;

    @InjectMock
    AuthoritiesDownloadService authoritiesDownloadService;

    @BeforeEach
    void setUp() {
        URL_PROPERTIES.forEach(p -> System.setProperty(p, "http://localhost:1/" + p));
        when(authoritiesDownloadService.fetchAuthoritiesXml()).thenReturn("<authorities/>".getBytes());
    }

    @AfterEach
    void tearDown() {
        URL_PROPERTIES.forEach(System::clearProperty);
    }

    private static Publisher.DownloadPublisher publisher(String urlProperty) {
        return Publisher.PUBLISHERS.stream()
            .filter(Publisher.DownloadPublisher.class::isInstance)
            .map(Publisher.DownloadPublisher.class::cast)
            .filter(p -> p.urlProperty().equals(urlProperty))
            .findFirst()
            .orElseThrow(() -> new AssertionError("No download publisher for " + urlProperty));
    }

    @Test
    void retriesAPersistentlyFailingPublisherThreeTimesAndLeavesTheOthersAlone() {
        Publisher.DownloadPublisher geojson = publisher(GEOJSON_URL_PROPERTY);
        doThrow(new RuntimeException("boom")).when(publicationsService).downloadResource(eq(geojson), any());

        task.download();

        // the first attempt and three retries
        verify(publicationsService, times(4)).downloadResource(eq(geojson), any());
        verify(publicationsService, times(1)).downloadResource(eq(publisher("kooste.tasks.download.url.peti.all")), any());
        verify(publicationsService, times(1)).downloadResource(eq(publisher("kooste.tasks.download.url.peti.rail")), any());
    }

    @Test
    void stopsRetryingAfterTheFirstSuccess() {
        Publisher.DownloadPublisher geojson = publisher(GEOJSON_URL_PROPERTY);
        doThrow(new RuntimeException("boom")).doNothing().when(publicationsService).downloadResource(eq(geojson), any());

        task.download();

        verify(publicationsService, times(2)).downloadResource(eq(geojson), any());
    }
}

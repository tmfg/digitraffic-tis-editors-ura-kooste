package fi.digitraffic.ura.kooste.scheduled;

import fi.digitraffic.ura.kooste.publications.PublicationsService;
import fi.digitraffic.ura.kooste.publications.model.Publisher;
import fi.digitraffic.ura.kooste.vaco.AuthoritiesDownloadService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DownloadTaskTest {

    private static final String GEOJSON_URL_PROPERTY = "kooste.tasks.download.url.peti.geojson";
    private static final List<String> URL_PROPERTIES = List.of(
        "kooste.tasks.download.url.peti.all",
        "kooste.tasks.download.url.peti.rail",
        GEOJSON_URL_PROPERTY);

    private PublicationsService publicationsService;
    private AuthoritiesDownloadService authoritiesDownloadService;
    private DownloadTask task;

    @BeforeEach
    void setUp() {
        URL_PROPERTIES.forEach(p -> System.setProperty(p, "http://localhost:1/" + p));
        publicationsService = mock(PublicationsService.class);
        authoritiesDownloadService = mock(AuthoritiesDownloadService.class);
        when(authoritiesDownloadService.fetchAuthoritiesXml()).thenReturn("<authorities/>".getBytes());
        task = new DownloadTask(publicationsService, authoritiesDownloadService);
        task.enabled = true;
        task.retryDelayMillis = 0;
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
    void downloadsTheGeoJsonPublisherWithoutAuthorities() {
        task.download();

        verify(publicationsService).downloadResource(eq(publisher(GEOJSON_URL_PROPERTY)), isNull());
    }

    @Test
    void failingGeoJsonPublisherDoesNotStopOrRepeatTheNetexPublishers() {
        Publisher.DownloadPublisher geojson = publisher(GEOJSON_URL_PROPERTY);
        doThrow(new RuntimeException("boom")).when(publicationsService).downloadResource(eq(geojson), any());

        task.download();

        // the first attempt and three retries
        verify(publicationsService, times(4)).downloadResource(eq(geojson), any());
        // each NeTEx publisher runs once, with the authorities
        verify(publicationsService, times(1)).downloadResource(eq(publisher("kooste.tasks.download.url.peti.all")), any());
        verify(publicationsService, times(1)).downloadResource(eq(publisher("kooste.tasks.download.url.peti.rail")), any());
    }

    @Test
    void failingNetexPublisherDoesNotStopTheGeoJsonPublisher() {
        Publisher.DownloadPublisher all = publisher("kooste.tasks.download.url.peti.all");
        doThrow(new RuntimeException("boom")).when(publicationsService).downloadResource(eq(all), any());

        task.download();

        verify(publicationsService, times(4)).downloadResource(eq(all), any());
        verify(publicationsService, times(1)).downloadResource(eq(publisher(GEOJSON_URL_PROPERTY)), any());
        verify(publicationsService, times(1)).downloadResource(eq(publisher("kooste.tasks.download.url.peti.rail")), any());
    }

    @Test
    void succeedsOnARetry() {
        Publisher.DownloadPublisher geojson = publisher(GEOJSON_URL_PROPERTY);
        doThrow(new RuntimeException("boom")).doNothing().when(publicationsService).downloadResource(eq(geojson), any());

        task.download();

        verify(publicationsService, times(2)).downloadResource(eq(geojson), any());
    }

    @Test
    void passesAuthoritiesToTheNetexPublishersOnly() {
        task.download();

        ArgumentCaptor<Map<String, byte[]>> entries = ArgumentCaptor.captor();
        verify(publicationsService).downloadResource(eq(publisher("kooste.tasks.download.url.peti.all")), entries.capture());
        assertThat(entries.getValue().keySet().stream().toList(), equalTo(List.of("authorities.xml")));
    }

    @Test
    void doesNothingWhenDisabled() {
        task.enabled = false;

        task.download();

        verify(publicationsService, never()).downloadResource(any(Publisher.DownloadPublisher.class), any());
    }
}

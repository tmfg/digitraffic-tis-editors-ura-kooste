package fi.digitraffic.ura.kooste.publications;

import fi.digitraffic.ura.kooste.metrics.PublicationMetricsService;
import fi.digitraffic.ura.kooste.publications.model.Publication;
import fi.digitraffic.ura.kooste.publications.model.Publisher;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.transfer.s3.S3TransferManager;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PublicationsServiceTests {

    /**
     * Regression: S3 returns at most 1000 keys per call, so the newest rail zips were dropped once
     * inbound/peti/ passed 1000 objects.
     */
    @Test
    void listsAllObjectsAcrossPages() {
        S3Client s3Client = mock(S3Client.class);
        when(s3Client.listObjectsV2Paginator(any(ListObjectsV2Request.class))).thenCallRealMethod();
        when(s3Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(
            ListObjectsV2Response.builder()
                .contents(S3Object.builder().key("inbound/peti/PETI-NeTEx-all-20260101000000.zip").build())
                .isTruncated(true)
                .nextContinuationToken("page-2")
                .build(),
            ListObjectsV2Response.builder()
                .contents(S3Object.builder().key("inbound/peti/PETI-NeTEx-rail-20261011150018.zip").build())
                .isTruncated(false)
                .build());

        // "prd" avoids s3Client.utilities(), which the mock does not stub.
        PublicationsService service = new PublicationsService(
            s3Client, mock(S3TransferManager.class), mock(PublicationMetricsService.class),
            "from-bucket", "to-bucket", "exports/", "prd", "300");

        List<String> keys = service.listObjectsInBucket("from-bucket", "inbound/peti/").stream().map(S3Object::key).toList();

        assertThat(keys, equalTo(List.of(
            "inbound/peti/PETI-NeTEx-all-20260101000000.zip",
            "inbound/peti/PETI-NeTEx-rail-20261011150018.zip")));
    }

    @Test
    void pathifyConcatenations() {
        assertAll(
            assertPath("/foo/bar", "/foo", "/bar"),
            assertPath("/foo/bar", "/foo", "bar"),
            assertPath("/foo/bar", "/foo/", "/bar"),
            assertPath("foo/bar", "foo", "/bar"),
            assertPath("foo/bar", "foo", "bar"),
            assertPath("foo/bar", "foo/", "/bar")
        );
    }

    private Executable assertPath(String expected, String... parts) {
        return () -> assertThat("Expected '" + expected + "' from " + Arrays.toString(parts), PublicationsService.pathify(parts), equalTo(expected));
    }

    /**
     * Each download publisher names the single zip entry. The GeoJSON zip must hold stops.geojson
     * and the NeTEx zips must still hold stops.xml, with the metadata label the metrics use.
     */
    @Test
    void zipsEachDownloadWithItsOwnEntryName() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/file", exchange -> {
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.getResponseBody().close();
        });
        server.start();
        try {
            URI uri = URI.create("http://localhost:" + server.getAddress().getPort() + "/file");
            assertAll(
                assertUpload(uri, "kooste.tasks.download.url.peti.geojson", "stops.geojson", "all", "inbound/peti/PETI-GeoJSON-all-"),
                assertUpload(uri, "kooste.tasks.download.url.peti.all", "stops.xml", "all", "inbound/peti/PETI-NeTEx-all-"),
                assertUpload(uri, "kooste.tasks.download.url.peti.rail", "stops.xml", "rail", "inbound/peti/PETI-NeTEx-rail-")
            );
        } finally {
            server.stop(0);
        }
    }

    /**
     * The public object name is codespace, export type and format display name. Kooste must publish
     * the GeoJSON file as PETI-all-GeoJSON.zip, like PETI-all-NeTEx.zip and PETI-all-GTFS.zip.
     */
    @Test
    void publishesTheGeoJsonFileAsPetiAllGeoJson() {
        Publisher.DownloadPublisher publisher = Publisher.PUBLISHERS.stream()
            .filter(Publisher.DownloadPublisher.class::isInstance)
            .map(Publisher.DownloadPublisher.class::cast)
            .filter(p -> p.urlProperty().equals("kooste.tasks.download.url.peti.geojson"))
            .findFirst()
            .orElseThrow(() -> new AssertionError("No GeoJSON download publisher"));

        assertThat(
            publisher.name() + "-" + publisher.exportType() + "-" + publisher.format().displayName + ".zip",
            equalTo("PETI-all-GeoJSON.zip"));
    }

    private Executable assertUpload(URI uri, String urlProperty, String expectedEntry, String expectedLabel, String expectedKeyPrefix) {
        return () -> {
            Publisher.DownloadPublisher publisher = Publisher.PUBLISHERS.stream()
                .filter(Publisher.DownloadPublisher.class::isInstance)
                .map(Publisher.DownloadPublisher.class::cast)
                .filter(p -> p.urlProperty().equals(urlProperty))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No download publisher for " + urlProperty));
            S3Client s3Client = mock(S3Client.class);
            List<String> entries = new ArrayList<>();
            List<PutObjectRequest> requests = new ArrayList<>();
            when(s3Client.putObject(any(PutObjectRequest.class), any(Path.class))).thenAnswer(invocation -> {
                requests.add(invocation.getArgument(0));
                try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(invocation.<Path>getArgument(1)))) {
                    ZipEntry entry;
                    while ((entry = zip.getNextEntry()) != null) {
                        entries.add(entry.getName());
                    }
                }
                return PutObjectResponse.builder().build();
            });
            PublicationsService service = new PublicationsService(
                s3Client, mock(S3TransferManager.class), mock(PublicationMetricsService.class),
                "from-bucket", "to-bucket", "exports/", "prd", "300");

            service.downloadResource(publisher, uri, true, Map.of(), new HashMap<>(), null);

            assertThat(entries, equalTo(List.of(expectedEntry)));
            assertThat(requests.size(), equalTo(1));
            assertThat(requests.get(0).key().startsWith(expectedKeyPrefix), equalTo(true));
            assertThat(publisher.exportPattern().matcher(requests.get(0).key().substring("inbound/peti/".length())).matches(), equalTo(true));
            assertThat(requests.get(0).metadata().get(publisher.exportPrefix() + ".name"), equalTo(expectedLabel));
        };
    }

    /**
     * Only the 4 tracked exports (URA-all, PETI-all, PETI-rail, PETI-all-GTFS) should
     * feed the size/freshness metrics - other labels (per-operator URA exports etc.)
     * would otherwise create unbounded custom metric dimension combinations.
     */
    @Test
    void identifiesMetricsTargetPublications() {
        assertAll(
            assertMetricsTarget(true, "URA", "all"),
            assertMetricsTarget(true, "PETI", "all"),
            assertMetricsTarget(true, "PETI", "rail"),
            assertMetricsTarget(false, "PETI", "geojson"),
            assertMetricsTarget(false, "URA", "SomeOperator"),
            assertMetricsTarget(false, "PETI", "UNSPECIFIED")
        );
    }

    private Executable assertMetricsTarget(boolean expected, String codespace, String label) {
        Publication publication = new Publication(codespace, label, ZonedDateTime.now(), "url", "file.zip", "NeTEx", 100L);
        return () -> assertThat(PublicationsService.isMetricsTarget(publication), equalTo(expected));
    }

    /**
     * Regression test for a bug where merged publications (e.g. URA's combined "all" export) were
     * stamped with the current wall-clock time instead of the real timestamp of the source data,
     * which made the freshness metric always report ~0 age and never detect stale data.
     */
    @Test
    void resolvesLatestTimestampFromSourcePublications() {
        ZonedDateTime oldest = ZonedDateTime.now().minusDays(2);
        ZonedDateTime newest = ZonedDateTime.now().minusHours(1);
        List<Publication> publications = List.of(
            publicationWithTimestamp(oldest),
            publicationWithTimestamp(newest),
            publicationWithTimestamp(oldest.plusHours(1))
        );

        assertThat(PublicationsService.resolveLatestTimestamp(publications), equalTo(newest));
    }

    @Test
    void resolvesLatestTimestampFallsBackToNowWhenEmpty() {
        ZonedDateTime before = ZonedDateTime.now();
        ZonedDateTime resolved = PublicationsService.resolveLatestTimestamp(List.of());
        ZonedDateTime after = ZonedDateTime.now();

        assertThat(!resolved.isBefore(before) && !resolved.isAfter(after), equalTo(true));
    }

    private Publication publicationWithTimestamp(ZonedDateTime timestamp) {
        return new Publication("codespace", "label", timestamp, "url", "file.zip", "NeTEx", 100L);
    }

    /**
     * This is a known defect in AWS Java SDK v2 which AWS is not going to fix.
     *
     * @see <a href="https://github.com/aws/aws-sdk-java-v2/issues/1828">GitHub.com: aws/aws-sdk-java-v2 issue #1828</a>
     * @see <a href="https://github.com/aws/aws-sdk-java-v2/issues/2624">GitHub.com: aws/aws-sdk-java-v2 issue #2624</a>
     */
    @Test
    void decodesMimeEncodedMetadataValues() {
        String decodedValue = "I'm a complex value with åäö";

        byte[] utf8Bytes = decodedValue.getBytes(StandardCharsets.UTF_8);
        String mimeEncodedValue = "=?UTF-8?B?" + Base64.getEncoder().encodeToString(utf8Bytes) + "?=";

        Map<String, String> metadata = Map.of("normal", "normal", "decodedButFaulty", decodedValue, "encoded", mimeEncodedValue);
        Map<String, String> expectedDecodedMetadata = Map.of("normal", "normal", "decodedButFaulty", decodedValue, "encoded", decodedValue);

        assertThat(PublicationsService.mimeDecodeValues(metadata), equalTo(expectedDecodedMetadata));
    }

    public static void main(String[] args) {
        String s = "åäö osa ø";
        Map<String, String> m = Map.of("x", s);
        Map<String, String> e = mimeEncodeValues(m);
        System.out.println("mimeEncodeValues(m) = " + e);
        System.out.println("PublicationsService.mimeDecodeValues(e) = " + PublicationsService.mimeDecodeValues(e));
        //                                    =?UTF-8?B?w  6  X  D  p  M  O  2  I  M  O  4?=
        Map<String, String> e2 = Map.of("y", "=?UTF-8?Q?=C3=A5=C3=A4=C3=B6_osa_=C3=B8?=");
        System.out.println("PublicationsService.mimeDecodeValues(e2) = " + PublicationsService.mimeDecodeValues(e2));
    }

    private static Map<String, String> mimeEncodeValues(Map<String, String> metadata) {
        Map<String, String> encodedMetadata = HashMap.newHashMap(metadata.size());
        for (Map.Entry<String, String> entry : metadata.entrySet()) {
            byte[] utf8Bytes = entry.getValue().getBytes(StandardCharsets.UTF_8);
            String base64Encoded = Base64.getEncoder().encodeToString(utf8Bytes);
            System.out.println("base64Encoded = " + base64Encoded);
            encodedMetadata.put(entry.getKey(), "=?UTF-8?B?" + base64Encoded + "?=");
        }
        return encodedMetadata;
    }
}

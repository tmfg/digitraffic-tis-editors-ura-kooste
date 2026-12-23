package fi.digitraffic.ura.kooste.scheduled;

import fi.digitraffic.ura.kooste.publications.PublicationsService;
import fi.digitraffic.ura.kooste.publications.model.Publisher;
import fi.digitraffic.ura.kooste.vaco.AuthoritiesDownloadService;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;


@ApplicationScoped
public class DownloadTask {
    private static final Logger logger = LoggerFactory.getLogger(DownloadTask.class);
    private static final int MAX_RETRIES = 3;
    private static final long RETRY_DELAY_MILLIS = 10_000L;

    private final PublicationsService publicationsService;
    private final AuthoritiesDownloadService authoritiesDownloadService;

    @ConfigProperty(name = "kooste.tasks.download.enabled", defaultValue = "true")
    boolean enabled;

    /** Pause between two attempts to download the same resource. */
    long retryDelayMillis = RETRY_DELAY_MILLIS;

    public DownloadTask(PublicationsService publicationsService, AuthoritiesDownloadService authoritiesDownloadService) {
        this.publicationsService = publicationsService;
        this.authoritiesDownloadService = authoritiesDownloadService;
    }

    @Scheduled(cron="${kooste.tasks.download.schedule1}", timeZone = "Europe/Helsinki")
    @Scheduled(cron="${kooste.tasks.download.schedule2}", timeZone = "Europe/Helsinki")
    void download() {
        if (!enabled) {
            logger.info("Download task is disabled. Skipping execution.");
            return;
        }

        // Attempt to fetch authorities.xml. If it fails, we can still proceed with the download of other resources.
        // Rae needs stops data so we don't want to fail the entire task if authorities.xml cannot be fetched.
        byte[] authoritiesXml = authoritiesDownloadService.fetchAuthoritiesXml();
        Map<String, byte[]> extraZipEntries = authoritiesXml != null
            ? Map.of("authorities.xml", authoritiesXml)
            : null;

        // Iterate through publishers and attempt to download resources. If authorities.xml was successfully fetched, it will be included in the download for publishers that require it.
        // Each publisher has its own retries, so a failing publisher neither stops nor repeats the others.
        Publisher.PUBLISHERS.forEach(publisher -> {
            if (publisher instanceof Publisher.DownloadPublisher downloadPublisher) {
                Map<String, byte[]> entries = downloadPublisher.includeAuthorities() ? extraZipEntries : null;
                downloadWithRetries(downloadPublisher, entries);
            }
        });
    }

    private void downloadWithRetries(Publisher.DownloadPublisher publisher, Map<String, byte[]> entries) {
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                logger.info("Attempting to download url {}", publisher.getURI());
                publicationsService.downloadResource(publisher, entries);
                return;
            } catch (Exception e) {
                if (attempt == MAX_RETRIES) {
                    logger.error("Giving up downloading {} {} after {} attempts", publisher.name(), publisher.exportType(), attempt + 1, e);
                    return;
                }
                logger.warn("Download of {} {} failed on attempt {}. Retrying.", publisher.name(), publisher.exportType(), attempt + 1, e);
                if (!pause()) {
                    return;
                }
            }
        }
    }

    /** @return false if {@code Thread.sleep} throws {@code InterruptedException} */
    private boolean pause() {
        try {
            Thread.sleep(retryDelayMillis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}

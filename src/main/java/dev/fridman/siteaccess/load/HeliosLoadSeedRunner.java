package dev.fridman.siteaccess.load;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Order(0)
@Profile("load")
@RequiredArgsConstructor
public class HeliosLoadSeedRunner implements ApplicationRunner {

    private final HeliosLoadSeeder seeder;
    private final ObjectMapper json;

    @Value("${app.load.fixture:perf/fixtures/morning-rush.json}")
    private String fixturePath;

    @Override
    public void run(ApplicationArguments args) throws Exception {
        Path path = Path.of(fixturePath);
        if (seeder.isLoaded()) {
            log.info("Helios load site {} is already present. Fixture path {}", HeliosLoadPlan.SITE_CODE, path.toAbsolutePath());
            return;
        }
        LoadFixture fixture = seeder.seed();
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        json.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), fixture);
        log.info(
                "HELIOS_LOAD layout={} anchor={} people={} permits={} gateEvents={} deny={} watch={} readyPool={} elapsedMs={} fixture={}",
                fixture.layoutVersion(),
                fixture.anchorDate(),
                fixture.counts().get("people"),
                fixture.counts().get("permits"),
                fixture.counts().get("gateEvents"),
                fixture.counts().get("deny"),
                fixture.counts().get("watch"),
                fixture.permits().size(),
                fixture.seedElapsedMs(),
                path.toAbsolutePath());
    }
}

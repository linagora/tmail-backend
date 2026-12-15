/********************************************************************
 *  As a subpart of Twake Mail, this file is edited by Linagora.    *
 *                                                                  *
 *  https://twake-mail.com/                                         *
 *  https://linagora.com                                            *
 *                                                                  *
 *  This file is subject to The Affero Gnu Public License           *
 *  version 3.                                                      *
 *                                                                  *
 *  https://www.gnu.org/licenses/agpl-3.0.en.html                   *
 *                                                                  *
 *  This program is distributed in the hope that it will be         *
 *  useful, but WITHOUT ANY WARRANTY; without even the implied      *
 *  warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR         *
 *  PURPOSE. See the GNU Affero General Public License for          *
 *  more details.                                                   *
 ********************************************************************/

package com.linagora.tmail.integration;

import java.net.URL;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.Optional;

import org.apache.james.GuiceModuleTestExtension;
import org.apache.james.rspamd.client.RspamdClientConfiguration;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import com.google.inject.Module;

/**
 * Rspamd with the tmail plugin (the linagora/rspamd image, built from tmail-third-party/rspamd/docker) and per user
 * Bayes, on its Redis. James uses its per user Bayes.
 */
public class LinagoraRspamdExtension implements GuiceModuleTestExtension {
    public static final String PASSWORD = "admin";
    // From an integration test module: integration-tests/<kind>/<module>
    private static final Path RSPAMD_MODULE = Paths.get("../../../tmail-third-party/rspamd");
    private static final Path RSPAMD_CONFIG = RSPAMD_MODULE.resolve("src/test/resources/rspamd-config");
    private static final int RSPAMD_PORT = 11334;

    private final Network network = Network.newNetwork();
    private final GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis").withTag("7.4"))
        .withNetwork(network)
        .withNetworkAliases("redis");
    private final GenericContainer<?> rspamd = new GenericContainer<>(new ImageFromDockerfile("linagora/rspamd-tmail-plugin-test", false)
            .withFileFromPath(".", RSPAMD_MODULE.resolve("docker")))
        .withNetwork(network)
        .withExposedPorts(RSPAMD_PORT)
        .withEnv("RSPAMD_REDIS_SERVERS", "redis:6379")
        .withEnv("RSPAMD_PASSWORD", PASSWORD)
        .withCopyFileToContainer(MountableFile.forHostPath(RSPAMD_CONFIG.resolve("statistic.conf")), "/etc/rspamd/local.d/statistic.conf")
        .withCopyFileToContainer(MountableFile.forHostPath(RSPAMD_CONFIG.resolve("redis.conf")), "/etc/rspamd/local.d/redis.conf")
        .withCopyFileToContainer(MountableFile.forHostPath(RSPAMD_CONFIG.resolve("worker-controller.inc")), "/etc/rspamd/local.d/worker-controller.inc")
        .withCopyFileToContainer(MountableFile.forHostPath(RSPAMD_CONFIG.resolve("tmail.conf")), "/etc/rspamd/local.d/tmail.conf")
        .waitingFor(Wait.forHttp("/ping").forPort(RSPAMD_PORT).withStartupTimeout(Duration.ofMinutes(2)));

    @Override
    public void beforeAll(ExtensionContext extensionContext) {
        redis.start();
        rspamd.start();
    }

    @Override
    public void afterAll(ExtensionContext extensionContext) {
        rspamd.stop();
        redis.stop();
        network.close();
    }

    @Override
    public Module getModule() {
        return binder -> binder.bind(RspamdClientConfiguration.class)
            .toInstance(new RspamdClientConfiguration(rspamdUrl(), PASSWORD, Optional.empty(), true));
    }

    private URL rspamdUrl() {
        try {
            return new URL("http://" + rspamd.getHost() + ":" + rspamd.getMappedPort(RSPAMD_PORT));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}

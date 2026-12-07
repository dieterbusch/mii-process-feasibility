package de.medizininformatik_initiative.process.feasibility.service;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import de.medizininformatik_initiative.process.feasibility.client.store.StoreClientFactory;
import de.medizininformatik_initiative.process.feasibility.client.variables.TestConstantsFeasibility;
import org.apache.http.conn.ssl.TrustSelfSignedStrategy;
import org.apache.http.ssl.SSLContexts;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Library;
import org.hl7.fhir.r4.model.Measure;
import org.hl7.fhir.r4.model.Task;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.DockerHealthcheckWaitStrategy;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyManagementException;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.UnrecoverableKeyException;
import java.security.cert.CertificateException;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
public class SelectRequestTargetsV2IT {

    private static final String PASSWORD = "password";
    private static final String TEST_RESOURCES_PATH = "de/medizininformatik_initiative/process/feasibility/e2e";
    private static final String KEYSTORE_PATH = TEST_RESOURCES_PATH + "/secrets/hrp_keystore.p12";
    private static final String TRUSTSTORE_PATH = TEST_RESOURCES_PATH + "/secrets/hrp_truststore.p12";

    private static Network network = Network.newNetwork();
    static final GenericContainer<?> dbContainer = new PostgreSQLContainer<>(
            "postgres:" + TestConstantsFeasibility.POSTGRES_VERSION)
            .withNetwork(network)
            .withNetworkAliases("db")
            .withDatabaseName("postgres")
            .withUsername("liquibase_user")
            .withPassword(PASSWORD)
            .withInitScript(TEST_RESOURCES_PATH + "/db/init.sql");
    static final GenericContainer<?> proxyContainer = new GenericContainer<>(
            "nginx:" + TestConstantsFeasibility.NGINX_VERSION)
            .withNetwork(network)
            .withNetworkAliases("hrp")
            .withExposedPorts(443)
            .withCopyFileToContainer(
                    MountableFile.forClasspathResource(TEST_RESOURCES_PATH + "/proxy/nginx.conf"),
                    "/etc/nginx/nginx.conf")
            .withCopyFileToContainer(
                    MountableFile.forClasspathResource(TEST_RESOURCES_PATH + "/proxy/conf.d"),
                    "/etc/nginx/conf.d")
            .withCopyFileToContainer(
                    MountableFile.forClasspathResource(
                            TEST_RESOURCES_PATH + "/secrets/proxy_certificate_and_int_cas.pem"),
                    "/run/secrets/proxy_certificate_and_int_cas.pem")
            .withCopyFileToContainer(
                    MountableFile.forClasspathResource(
                            TEST_RESOURCES_PATH + "/secrets/proxy_certificate_private_key.pem"),
                    "/run/secrets/proxy_certificate_private_key.pem")
            .withCopyFileToContainer(
                    MountableFile.forClasspathResource(
                            TEST_RESOURCES_PATH + "/secrets/proxy_trusted_client_cas.pem"),
                    "/run/secrets/proxy_trusted_client_cas.pem")
            .dependsOn(dbContainer);
    static final GenericContainer<?> hrpFhirContainer = new GenericContainer<>(
            "ghcr.io/datasharingframework/fhir:2.1.2")
            .withNetwork(network)
            .withNetworkAliases("hrp-fhir-app")
            .withCopyFileToContainer(MountableFile.forClasspathResource(TEST_RESOURCES_PATH
                    + "/hrp/fhir/conf/bundle.xml"), "/opt/fhir/conf/bundle.xml")
            .withCopyFileToContainer(MountableFile.forClasspathResource(TEST_RESOURCES_PATH + "/hrp/fhir/log"),
                    "/opt/fhir/log")
            .withCopyFileToContainer(MountableFile.forClasspathResource(TEST_RESOURCES_PATH +
                    "/secrets/app_client_trust_certificates.pem"), "/secrets/app_client_trust_certificates.pem")
            .withCopyFileToContainer(MountableFile.forClasspathResource(TEST_RESOURCES_PATH +
                    "/secrets/app_hrp_client_certificate.pem"), "/secrets/app_hrp_client_certificate.pem")
            .withCopyFileToContainer(MountableFile.forClasspathResource(TEST_RESOURCES_PATH +
                            "/secrets/app_hrp_client_certificate_private_key.pem"),
                    "/secrets/app_hrp_client_certificate_private_key.pem")
            .withEnv("DEV_DSF_SERVER_AUTH_TRUST_CLIENT_CERTIFICATE_CAS",
                    "/secrets/app_client_trust_certificates.pem")
            .withEnv("DEV_DSF_FHIR_CLIENT_TRUST_SERVER_CERTIFICATE_CAS",
                    "/secrets/app_client_trust_certificates.pem")
            .withEnv("DEV_DSF_FHIR_CLIENT_CERTIFICATE", "/secrets/app_hrp_client_certificate.pem")
            .withEnv("DEV_DSF_FHIR_CLIENT_CERTIFICATE_PRIVATE_KEY",
                    "/secrets/app_hrp_client_certificate_private_key.pem")
            .withEnv("DEV_DSF_FHIR_CLIENT_CERTIFICATE_PRIVATE_KEY_PASSWORD", PASSWORD)
            .withEnv("DEV_DSF_FHIR_DB_LIQUIBASE_PASSWORD", PASSWORD)
            .withEnv("DEV_DSF_FHIR_DB_USER_PASSWORD", PASSWORD)
            .withEnv("DEV_DSF_FHIR_DB_USER_PERMANENT_DELETE_PASSWORD", PASSWORD)
            .withEnv("DEV_DSF_FHIR_DB_URL", "jdbc:postgresql://db:5432/hrp_fhir")
            .withEnv("DEV_DSF_FHIR_DB_USER_GROUP", "hrp_fhir_users")
            .withEnv("DEV_DSF_FHIR_DB_USER_USERNAME", "hrp_fhir_server_user")
            .withEnv("DEV_DSF_FHIR_DB_USER_PERMANENT_DELETE_GROUP", "hrp_fhir_permanent_delete_users")
            .withEnv("DEV_DSF_FHIR_DB_USER_PERMANENT_DELETE_USERNAME", "hrp_fhir_server_permanent_delete_user")
            .withEnv("DEV_DSF_FHIR_SERVER_BASE_URL", "https://hrp/fhir")
            .withEnv("DEV_DSF_FHIR_SERVER_ORGANIZATION_IDENTIFIER_VALUE", "Test_HRP")
            .withEnv("DEV_DSF_FHIR_SERVER_ORGANIZATION_THUMBPRINT",
                    "35b68d6bf4591cb9b2db79b74caeeff6cba0c5ae535213cba28a018e249c613e762fc78dd9d0c866f1dcaf9afcb57c9e744a55d7270d9473e434dc99a92ce549")
            .waitingFor(new DockerHealthcheckWaitStrategy())
            .dependsOn(dbContainer, proxyContainer);
    static final GenericContainer<?> hrpBpeContainer = new GenericContainer<>(
            "ghcr.io/datasharingframework/bpe:2.1.2")
            .withNetwork(network)
            .withNetworkAliases("bpe-app")
            .withCopyFileToContainer(MountableFile.forClasspathResource(TEST_RESOURCES_PATH + "/hrp/bpe/process"),
                    "/opt/bpe/process")
            .withCopyFileToContainer(MountableFile.forClasspathResource(TEST_RESOURCES_PATH + "/hrp/bpe/log"),
                    "/opt/bpe/log")
            .withCopyFileToContainer(MountableFile
                            .forClasspathResource(TEST_RESOURCES_PATH + "/secrets/app_client_trust_certificates.pem"),
                    "/secrets/app_client_trust_certificates.pem")
            .withCopyFileToContainer(MountableFile
                            .forClasspathResource(TEST_RESOURCES_PATH + "/secrets/app_hrp_client_certificate.pem"),
                    "/secrets/app_hrp_client_certificate.pem")
            .withCopyFileToContainer(MountableFile.forClasspathResource(
                            TEST_RESOURCES_PATH + "/secrets/app_hrp_client_certificate_private_key.pem"),
                    "/secrets/app_hrp_client_certificate_private_key.pem")
            .withEnv("DEV_DSF_SERVER_AUTH_TRUST_CLIENT_CERTIFICATE_CAS",
                    "/secrets/app_client_trust_certificates.pem")
            .withEnv("DEV_DSF_BPE_DB_LIQUIBASE_PASSWORD", PASSWORD)
            .withEnv("DEV_DSF_BPE_DB_USER_PASSWORD", PASSWORD)
            .withEnv("DEV_DSF_BPE_DB_USER_ENGINE_PASSWORD", PASSWORD)
            .withEnv("DEV_DSF_BPE_FHIR_CLIENT_TRUST_SERVER_CERTIFICATE_CAS",
                    "/secrets/app_client_trust_certificates.pem")
            .withEnv("DEV_DSF_BPE_FHIR_CLIENT_CERTIFICATE", "/secrets/app_hrp_client_certificate.pem")
            .withEnv("DEV_DSF_BPE_FHIR_CLIENT_CERTIFICATE_PRIVATE_KEY",
                    "/secrets/app_hrp_client_certificate_private_key.pem")
            .withEnv("DEV_DSF_BPE_FHIR_CLIENT_CERTIFICATE_PRIVATE_KEY_PASSWORD", PASSWORD)
            .withEnv("DEV_DSF_BPE_DB_URL", "jdbc:postgresql://db/hrp_bpe")
            .withEnv("DEV_DSF_BPE_DB_USER_GROUP", "hrp_bpe_users")
            .withEnv("DEV_DSF_BPE_DB_USER_USERNAME", "hrp_bpe_server_user")
            .withEnv("DEV_DSF_BPE_DB_USER_ENGINE_GROUP", "hrp_camunda_users")
            .withEnv("DEV_DSF_BPE_DB_USER_ENGINE_USERNAME", "hrp_camunda_server_user")
            .withEnv("DEV_DSF_BPE_FHIR_SERVER_BASE_URL", "https://hrp/fhir")
            .waitingFor(new DockerHealthcheckWaitStrategy())
            .dependsOn(dbContainer, proxyContainer, hrpFhirContainer);

    @AfterAll
    public static void tearDown() {
        hrpBpeContainer.stop();
        hrpFhirContainer.stop();
        proxyContainer.stop();
        dbContainer.stop();
        network.close();
    }

    @Test
    @DisplayName("Stale broker task is marked failed before storing resources locally")
    public void staleTaskIsNotProcessed() throws Exception {
        dbContainer.start();
        proxyContainer.start();
        hrpFhirContainer.start();
        var requestTimeout = "PT5S";
        var config = """
                general:
                  requestTaskTimeout: %s
                networks:
                  medizininformatik-initiative.de:
                    distributeAsBroker: true
                    distributeAsSubscriber: false
                    stores: [unused]
                stores:
                  unused:
                    baseUrl: http://127.0.0.1:1/fhir
                    evaluationStrategy: cql
                    requestTimeout: 1000
                """.formatted(requestTimeout);
        // A store is required by settings validation, but not used for broker execution.
        hrpBpeContainer.withEnv("DE_MEDIZININFORMATIK_INITIATIVE_FEASIBILITY_DSF_PROCESS_CONFIGURATION", config);
        hrpBpeContainer.start();
        hrpBpeContainer.stop();
        var baseUrl = "https://%s:%d/hrp/fhir/".formatted(proxyContainer.getHost(), proxyContainer.getMappedPort(443));
        var client = getClient(baseUrl);
        var bundle = (Bundle) client.getFhirContext()
                .newJsonParser()
                .parseResource(
                        Files.readString(getResourceFilePath("fhir/feasibility-request-bundle.json")));
        // Reuse the Measure/Library fixture, but start the broker's execute process directly.
        var task = bundle.getEntry().stream().map(Bundle.BundleEntryComponent::getResource)
                .filter(Task.class::isInstance).map(Task.class::cast).findFirst().orElseThrow();

        var library = bundle.getEntry().stream()
                .map(Bundle.BundleEntryComponent::getResource)
                .filter(Library.class::isInstance)
                .map(Library.class::cast)
                .findFirst()
                .orElseThrow();

        var measure = bundle.getEntry().stream()
                .map(Bundle.BundleEntryComponent::getResource)
                .filter(Measure.class::isInstance)
                .map(Measure.class::cast)
                .findFirst()
                .orElseThrow();

// Assign an unambiguous canonical URL
        library.setUrl("https://hrp/fhir/Library/" + java.util.UUID.randomUUID());

// Persist the library before creating the measure
        var libraryOutcome = client.create()
                .resource(library)
                .execute();

        assertThat(libraryOutcome.getId()).isNotNull();

// Reference the persisted library by its canonical URL
        measure.getLibrary().clear();
        measure.addLibrary(library.getUrl());

// Persist the measure
        var measureOutcome = client.create()
                .resource(measure)
                .execute();

        assertThat(measureOutcome.getId()).isNotNull();

        var measureId = measureOutcome.getId().getIdPart();

        var measureBundle = client.search()
                .forResource(Measure.class)
                .where(Measure.RES_ID.exactly().code(measureId))
                .include(Measure.INCLUDE_DEPENDS_ON)
                .returnBundle(Bundle.class)
                .execute();

        assertThat(measureBundle.getEntry())
                .anyMatch(entry -> entry.getResource() instanceof Library);

        String executeUrl = "http://medizininformatik-initiative.de/bpe/Process/feasibilityExecute";
        var activityDefinitions = client.search().forResource(org.hl7.fhir.r4.model.ActivityDefinition.class)
                .returnBundle(Bundle.class).execute();
        var executeDefinition = activityDefinitions.getEntry().stream()
                .map(Bundle.BundleEntryComponent::getResource)
                .filter(org.hl7.fhir.r4.model.ActivityDefinition.class::isInstance)
                .map(org.hl7.fhir.r4.model.ActivityDefinition.class::cast)
                .filter(ad -> executeUrl.equals(ad.getUrl()))
                .filter(ad -> ad.getStatus() == org.hl7.fhir.r4.model.Enumerations.PublicationStatus.ACTIVE)
                .findFirst().orElseThrow(() -> new AssertionError("feasibilityExecute is not deployed"));
        String version = executeDefinition.getVersion();
        task.getMeta().getProfile().clear();
        task.getMeta().addProfile("http://medizininformatik-initiative.de/fhir/StructureDefinition/feasibility-task-execute|"
                + version);
        task.setInstantiatesCanonical(executeUrl + "|" + version);
        task.setAuthoredOn(new java.util.Date());
        String bpmnSystem = "http://dsf.dev/fhir/CodeSystem/bpmn-message";
        for (Task.ParameterComponent input : task.getInput()) {
            var coding = input.getType().getCodingFirstRep();
            if (bpmnSystem.equals(coding.getSystem()) && "message-name".equals(coding.getCode())) {
                input.setValue(new org.hl7.fhir.r4.model.StringType("feasibilityExecuteMessage"));
            } else if ("measure-reference".equals(coding.getCode())) {
                input.setValue(new org.hl7.fhir.r4.model.Reference("https://hrp/fhir/Measure/" + measureId));
            }
        }
        var correlation = task.addInput();
        correlation.getType().addCoding().setSystem(bpmnSystem).setCode("correlation-key");
        correlation.setValue(new org.hl7.fhir.r4.model.StringType(java.util.UUID.randomUUID().toString()));
        var taskId = client.create().resource(task).execute()
                .getId()
                .withServerBase(baseUrl, "Task")
                .toVersionless();
        var originalTask = client.read().resource(Task.class).withUrl(taskId).execute();
        assertThat(originalTask.getStatus()).isEqualTo(Task.TaskStatus.REQUESTED);
        var measuresBefore = resourceIds(client, Measure.class);
        var librariesBefore = resourceIds(client, Library.class);

        // The FHIR server timestamps the REQUESTED version; expire it while BPE is stopped.
        Thread.sleep(java.time.Duration.parse(requestTimeout).toMillis() + 1000);
        hrpBpeContainer.start();
        var deadline = System.nanoTime() + java.time.Duration.ofMinutes(2).toNanos();
        var taskResponse = client.read().resource(Task.class).withUrl(taskId).execute();
        while (Set.of(Task.TaskStatus.REQUESTED, Task.TaskStatus.INPROGRESS).contains(taskResponse.getStatus())
                && System.nanoTime() < deadline) {
            Thread.sleep(1000);
            taskResponse = client.read().resource(Task.class).withUrl(taskId).execute();
        }
        assertThat(taskResponse.getStatus()).describedAs("persisted task status (must not remain in-progress)")
                .isEqualTo(Task.TaskStatus.FAILED);
        assertThat(taskResponse.getOutput()).anySatisfy(output ->
                assertThat(output.getValue().toString()).contains(taskId.getIdPart(), "stale", requestTimeout));
        assertThat(taskResponse.getInput()).hasSameSizeAs(originalTask.getInput());
        for (int i = 0; i < originalTask.getInput().size(); i++) {
            assertThat(taskResponse.getInput().get(i).equalsDeep(originalTask.getInput().get(i)))
                    .as("original task input %s must be preserved", i).isTrue();
        }
        assertThat(resourceIds(client, Measure.class)).isEqualTo(measuresBefore);
        assertThat(resourceIds(client, Library.class)).isEqualTo(librariesBefore);
    }

    private Set<String> resourceIds(IGenericClient client,
                                    Class<? extends org.hl7.fhir.r4.model.Resource> resourceType) {
        Bundle page = client.search().forResource(resourceType).returnBundle(Bundle.class).execute();
        Set<String> ids = new java.util.HashSet<>();
        while (true) {
            page.getEntry().stream().filter(Bundle.BundleEntryComponent::hasResource)
                    .map(entry -> entry.getResource().getIdElement().getIdPart()).forEach(ids::add);
            if (page.getLink(Bundle.LINK_NEXT) == null) {
                return ids;
            }
            page = client.loadPage().next(page).execute();
        }
    }

    private IGenericClient getClient(String baseUrl) throws NoSuchAlgorithmException, KeyManagementException,
            KeyStoreException, CertificateException, IOException, UnrecoverableKeyException {
        var password = PASSWORD.toCharArray();
        var sslContext = SSLContexts.custom()
                .loadKeyMaterial(new File(getResourceFilePath(KEYSTORE_PATH).toString()), password, password)
                .loadTrustMaterial(new File(getResourceFilePath(TRUSTSTORE_PATH).toString()), password,
                        new TrustSelfSignedStrategy())
                .build();
        var client = new StoreClientFactory(FhirContext.forR4(), sslContext).newGenericClient(baseUrl);
        return client;
    }

    private Path getResourceFilePath(String keystorePath) {
        return Paths.get(Thread.currentThread().getContextClassLoader().getResource(keystorePath).getFile());
    }
}

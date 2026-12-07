package de.medizininformatik_initiative.process.feasibility.service;

import de.medizininformatik_initiative.process.feasibility.BundleRepository;
import de.medizininformatik_initiative.process.feasibility.CanonicalFixer;
import de.medizininformatik_initiative.process.feasibility.util.StaleTaskException;
import de.medizininformatik_initiative.process.feasibility.variables.ConstantsFeasibility;
import dev.dsf.bpe.v1.ProcessPluginApi;
import dev.dsf.bpe.v1.activity.AbstractServiceDelegate;
import dev.dsf.bpe.v1.variables.Variables;
import dev.dsf.fhir.client.FhirWebserviceClient;
import org.camunda.bpm.engine.delegate.DelegateExecution;
import org.hl7.fhir.r4.model.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Extended process step to store feasibility library and measure on the local DSF-FHIR
 *
 * @author <a href="mailto:dieter.busch@uni-bielefeld.de">Dieter Busch</a>
 */
public class StoreFeasibilityResourcesLocally extends AbstractServiceDelegate
        implements InitializingBean, BundleRepository, CanonicalFixer {

    private static final String URL_UUID_PREFIX = "urn:uuid:";

    private static final Logger logger = LoggerFactory.getLogger(StoreFeasibilityResourcesLocally.class);

    private final FhirWebserviceClient localWebserviceClient;

    private final Duration taskRequestTimeout;

    public StoreFeasibilityResourcesLocally(ProcessPluginApi api,
                                            Duration taskRequestTimeout) {
        super(api);
        this.taskRequestTimeout = taskRequestTimeout;
        this.localWebserviceClient = api.getFhirWebserviceClientProvider().getLocalWebserviceClient();
    }

    @Override
    protected void doExecute(DelegateExecution delegateExecution, Variables variables) {
        logger.info("doExecute store feasibility resource for distribution");

        var startTask = variables.getStartTask();
        var requestDate = getRequestDate(startTask);

        // Reject stale tasks before storing resources
        checkRequestDate(startTask, requestDate);

        Measure measureFromRequest = variables.getResource(ConstantsFeasibility.VARIABLE_MEASURE);
        Library libraryFromRequest = variables.getResource(ConstantsFeasibility.VARIABLE_LIBRARY);

        fixCanonical(measureFromRequest, libraryFromRequest);

        var transactionResponse = storeTransactionBundle(measureFromRequest, libraryFromRequest);

        String newMeasureId =
                findIdPartInFirstBundleResourceType(transactionResponse, ResourceType.Measure);

        // Revalidate before modifying the original task input
        checkRequestDate(startTask, requestDate);

        fixMeasureInTaskLocal(newMeasureId, variables.getLatestTask());
    }

    private void fixMeasureInTaskLocal(String newMeasureId, Task task) {
        String measureRef = "Measure/" + newMeasureId;
        try {
            task.getInput().stream().filter(e ->
                    ConstantsFeasibility.CODESYSTEM_FEASIBILITY.equals(e.getType().getCoding().get(0).getSystem())
            ).findFirst().ifPresent(e ->
                    e.setValue(new Reference(measureRef)));
        } catch (Exception e) {
            logger.error("Can`t create Task with measure reference {}.", measureRef);
            throw e;
        }
    }

    private void checkRequestDate(Task task, Instant requestDate) {
        if (requestDate == null) {
            return;
        }

        var currentDate = Instant.now();

        if (requestDate.isBefore(currentDate.minus(taskRequestTimeout))) {
            var taskId = api.getTaskHelper()
                    .getLocalVersionlessAbsoluteUrl(task);

            logger.error(
                    "Task was requested too long ago [task: {}, request date: {}, current date: {}, request timeout: {}]",
                    taskId,
                    requestDate,
                    currentDate,
                    taskRequestTimeout);

            throw new StaleTaskException(
                    taskId,
                    requestDate,
                    currentDate,
                    taskRequestTimeout);
        }
    }

    private Instant getRequestDate(Task task) {
        try {
            return localWebserviceClient
                    .history(Task.class, task.getIdElement().getIdPart())
                    .getEntry().stream()
                    .map(Bundle.BundleEntryComponent::getResource)
                    .filter(Task.class::isInstance)
                    .map(Task.class::cast)
                    .filter(t -> t.getStatus() == Task.TaskStatus.REQUESTED)
                    .map(t -> t.getMeta().getLastUpdated().toInstant())
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(
                            "No requested task found in history for task: %s"
                                    .formatted(task.getIdElement()
                                            .toVersionless().getValue())));
        } catch (Exception e) {
            logger.error(
                    "Unable to determine request date for task [{}]. "
                            + "Continuing without request timeout validation.",
                    task.getIdElement().toVersionless().getValue(),
                    e);
            return null;
        }
    }

    @Override
    public Bundle storeBundle(Bundle bundle) {
        fixRequest(bundle.getEntry());
        logger.info("Store (StoreFeasibilityResourcesLocally.storeBundle) client base URL: {}", localWebserviceClient.getBaseUrl());
        return localWebserviceClient.postBundle(bundle);
    }

    private void fixRequest(List<Bundle.BundleEntryComponent> entry) {
        for (Bundle.BundleEntryComponent eb : entry) {
            eb.getResource().setId((String) null);
            eb.setFullUrl(URL_UUID_PREFIX + UUID.randomUUID());
        }
    }

}

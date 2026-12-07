package de.medizininformatik_initiative.process.feasibility.service;

import de.medizininformatik_initiative.process.feasibility.util.StaleTaskException;
import dev.dsf.bpe.v1.ProcessPluginApi;
import dev.dsf.bpe.v1.variables.Variables;
import dev.dsf.fhir.client.FhirWebserviceClient;
import org.camunda.bpm.engine.delegate.DelegateExecution;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Library;
import org.hl7.fhir.r4.model.Measure;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Task;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import dev.dsf.fhir.client.PreferReturnMinimalWithRetry;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static de.medizininformatik_initiative.process.feasibility.variables.ConstantsFeasibility.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class StoreFeasibilityResourcesLocallyTest {

    private static final Duration TIMEOUT = Duration.ofMinutes(5);
    private static final Instant REQUEST_DATE = Instant.parse("2026-12-03T17:03:15Z");
    private static final String TASK_ID = "broker-task";
    private static final String TASK_URL = "https://broker.example/fhir/Task/" + TASK_ID;
    private static final String ORIGINAL_MEASURE = "https://requester.example/fhir/Measure/original";
    private static final String LOCAL_MEASURE_ID = "local-measure";

    private ProcessPluginApi api;
    private FhirWebserviceClient client;
    private Variables variables;
    private DelegateExecution execution;
    private StoreFeasibilityResourcesLocally service;
    private Task task;

    @BeforeEach
    void setUp() {
        api = mock(ProcessPluginApi.class, RETURNS_DEEP_STUBS);
        client = mock(FhirWebserviceClient.class);
        when(api.getFhirWebserviceClientProvider().getLocalWebserviceClient()).thenReturn(client);
        variables = mock(Variables.class);
        execution = mock(DelegateExecution.class, RETURNS_DEEP_STUBS);
        service = new StoreFeasibilityResourcesLocally(api, TIMEOUT);

        task = new Task().setStatus(Task.TaskStatus.INPROGRESS);
        task.setId("Task/" + TASK_ID);
        task.getMeta().setLastUpdated(Date.from(REQUEST_DATE.plusSeconds(3000)));
        task.addInput().getType().addCoding()
                .setSystem(CODESYSTEM_FEASIBILITY)
                .setCode(CODESYSTEM_FEASIBILITY_VALUE_MEASURE_REFERENCE);
        task.getInputFirstRep().setValue(new Reference(ORIGINAL_MEASURE));

        Task requested = task.copy().setStatus(Task.TaskStatus.REQUESTED);
        requested.getMeta().setLastUpdated(Date.from(REQUEST_DATE));
        Bundle history = new Bundle().setType(Bundle.BundleType.HISTORY);
        history.addEntry().setResource(task.copy());
        history.addEntry().setResource(requested);
        when(client.history(Task.class, TASK_ID)).thenReturn(history);
        when(variables.getStartTask()).thenReturn(task);
        when(api.getTaskHelper().getLocalVersionlessAbsoluteUrl(task)).thenReturn(TASK_URL);
    }

    @Test
    @DisplayName("Stale broker task is rejected before storing resources or rewriting its input")
    void staleBeforeStorage() {
        Instant now = REQUEST_DATE.plus(Duration.ofMinutes(50));
        try (var clock = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
            clock.when(Instant::now).thenReturn(now);
            assertThatThrownBy(() -> service.doExecute(execution, variables))
                    .isInstanceOf(StaleTaskException.class)
                    .hasMessageContaining(TASK_URL)
                    .hasMessageContaining("PT5M");
        }
        verify(client).history(Task.class, TASK_ID);
        verify(client, never()).postBundle(any(Bundle.class));
        verify(variables, never()).getResource(any());
        verify(variables, never()).getLatestTask();
        assertOriginalReference();
    }

    @Test
    @DisplayName("Task that expires during storage is rejected before rewriting its input")
    void expiresDuringStorage() {
        stubResources();
        AtomicReference<Instant> now = new AtomicReference<>(REQUEST_DATE.plusSeconds(299));
        Instant expired = REQUEST_DATE.plusSeconds(301);
        Bundle response = transactionResponse();
        when(client.postBundle(any(Bundle.class))).thenAnswer(invocation -> {
            now.set(expired);
            return response;
        });
        try (var clock = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
            clock.when(Instant::now).thenAnswer(invocation -> now.get());
            assertThatThrownBy(() -> service.doExecute(execution, variables))
                    .isInstanceOf(StaleTaskException.class)
                    .hasMessageContaining("PT5M");
        }
        verify(client).history(Task.class, TASK_ID);
        verify(client).postBundle(any(Bundle.class));
        verify(variables, never()).getLatestTask();
        assertOriginalReference();
    }

    @Test
    @DisplayName("Fresh task retains broker redistribution and uses one history request")
    void freshTaskUsesLocalMeasureReference() {
        stubResources();
        when(variables.getLatestTask()).thenReturn(task);
        when(client.postBundle(any(Bundle.class))).thenReturn(transactionResponse());
        Instant now = REQUEST_DATE.plusSeconds(60);
        try (var clock = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
            clock.when(Instant::now).thenReturn(now);
            service.doExecute(execution, variables);
        }
        var ordered = inOrder(client, variables);
        ordered.verify(client).history(Task.class, TASK_ID);
        ordered.verify(client).postBundle(any(Bundle.class));
        ordered.verify(variables).getLatestTask();
        verify(client, times(1)).history(Task.class, TASK_ID);
        assertThat(measureReference()).isEqualTo("Measure/" + LOCAL_MEASURE_ID);
    }

    @Test
    @DisplayName("DSF delegate marks a stale task failed and requests process termination")
    void delegateFailureHandling() throws Exception {
        when(api.getVariables(execution)).thenReturn(variables);
        when(variables.getTasks()).thenReturn(List.of(task));

        var minimalReturn = mock(PreferReturnMinimalWithRetry.class);
        when(client.withMinimalReturn()).thenReturn(minimalReturn);

        when(execution.getProcessInstanceId()).thenReturn("broker-process");

        var runtimeService = execution.getProcessEngine().getRuntimeService();
        Instant now = REQUEST_DATE.plus(Duration.ofMinutes(50));

        try (var clock = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
            clock.when(Instant::now).thenReturn(now);
            service.execute(execution);
        }

        assertThat(task.getStatus()).isEqualTo(Task.TaskStatus.FAILED);

        assertThat(task.getOutput()).anySatisfy(output ->
                assertThat(output.getValue().toString()).contains("stale", "PT5M"));

        assertOriginalReference();

        verify(minimalReturn).update(task);

        verify(runtimeService).deleteProcessInstance(
                eq("broker-process"),
                contains("stale")
        );

        verify(client, never()).postBundle(any(Bundle.class));
    }

    private void stubResources() {
        Measure measure = new Measure();
        measure.setUrl(ORIGINAL_MEASURE);
        Library library = new Library();
        library.setUrl("urn:uuid:original-library");
        when(variables.<Measure>getResource(VARIABLE_MEASURE)).thenReturn(measure);
        when(variables.<Library>getResource(VARIABLE_LIBRARY)).thenReturn(library);
    }

    private Bundle transactionResponse() {
        Bundle response = new Bundle().setType(Bundle.BundleType.TRANSACTIONRESPONSE);
        Measure local = new Measure();
        local.setId("Measure/" + LOCAL_MEASURE_ID);
        response.addEntry().setResource(local);
        return response;
    }

    private String measureReference() {
        return ((Reference) task.getInputFirstRep().getValue()).getReference();
    }

    private void assertOriginalReference() {
        assertThat(measureReference()).isEqualTo(ORIGINAL_MEASURE);
    }
}

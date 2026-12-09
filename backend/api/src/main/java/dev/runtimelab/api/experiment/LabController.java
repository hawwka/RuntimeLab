package dev.runtimelab.api.experiment;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import dev.runtimelab.api.worker.CommandReceipt;
import dev.runtimelab.api.worker.LabSnapshot;
import dev.runtimelab.api.worker.WorkerSupervisor;
import dev.runtimelab.protocol.Command;
import dev.runtimelab.protocol.ExperimentConfig;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping(path = "/api/v1", produces = APPLICATION_JSON_VALUE)
class LabController {
    private final WorkerSupervisor worker;

    LabController(WorkerSupervisor worker) {
        this.worker = worker;
    }

    @GetMapping("/health")
    Health health() {
        return new Health("UP");
    }

    @GetMapping("/lab")
    ResponseEntity<LabSnapshot> lab() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(worker.snapshot());
    }

    @PostMapping(path = "/experiments", consumes = APPLICATION_JSON_VALUE)
    ResponseEntity<CommandReceipt> start(@RequestBody ExperimentConfig config) {
        return accepted(worker.execute(new Command.Start(UUID.randomUUID(), config)));
    }

    @PostMapping(path = "/experiments/{runId}/stop", consumes = APPLICATION_JSON_VALUE)
    ResponseEntity<CommandReceipt> stop(@PathVariable("runId") String runId, @RequestBody JsonNode body) {
        requireEmptyObject(body);
        return accepted(worker.execute(new Command.Stop(parseRunId(runId))));
    }

    @PostMapping(path = "/memory/release", consumes = APPLICATION_JSON_VALUE)
    ResponseEntity<CommandReceipt> release(@RequestBody JsonNode body) {
        requireEmptyObject(body);
        return accepted(worker.execute(new Command.Release()));
    }

    @PostMapping(path = "/gc/request", consumes = APPLICATION_JSON_VALUE)
    ResponseEntity<CommandReceipt> requestGc(@RequestBody JsonNode body) {
        requireEmptyObject(body);
        return accepted(worker.execute(new Command.RequestGc()));
    }

    @PostMapping(path = "/worker/reset", consumes = APPLICATION_JSON_VALUE)
    ResponseEntity<CommandReceipt> reset(@RequestBody JsonNode body) {
        requireEmptyObject(body);
        return accepted(worker.reset());
    }

    private static ResponseEntity<CommandReceipt> accepted(CommandReceipt receipt) {
        return ResponseEntity.accepted().body(receipt);
    }

    private static void requireEmptyObject(JsonNode body) {
        if (!body.isObject() || !body.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Expected an empty JSON object.");
        }
    }

    private static UUID parseRunId(String value) {
        try {
            UUID id = UUID.fromString(value);
            if (id.toString().equalsIgnoreCase(value)) {
                return id;
            }
        } catch (IllegalArgumentException invalid) {
            // Return the same error for every malformed UUID.
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Expected a UUID runId in 8-4-4-4-12 form.");
    }

    record Health(String status) {
    }
}

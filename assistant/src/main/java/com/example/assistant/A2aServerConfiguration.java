package com.example.assistant;

import org.a2aproject.sdk.server.agentexecution.AgentExecutor;
import org.a2aproject.sdk.spec.*;
import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.a2a.server.AgentExecutorAdapter;
import org.springframework.ai.agent.a2a.server.ConvertingAgent;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.FileCheckpointStore;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.ai.graph.Graph;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.File;
import java.util.List;

/**
 * Exposes the adoption agent over the A2A (Agent2Agent) protocol.
 * <p>
 * The HTTP transport, JSON-RPC handlers, task store and event wiring come from the
 * springaicommunity spring-ai-a2a-server-autoconfigure starter. This configuration
 * only contributes the two beans the auto-configuration requires: the agent card and
 * the agent executor.
 * <pre>
 *   POST /              -> MessageController (A2A v0.3 + v1.0 JSON-RPC)
 *     -> DefaultRequestHandler (task lifecycle, event queues)
 *       -> AgentExecutorAdapter (spring-ai-agent-a2a-server)
 *         -> ConvertingAgent (A2A parts <-> domain types)
 *           -> the GraphAgent from Adoptions
 * </pre>
 * The A2A contextId maps to the agent's sessionId and the A2A taskId to its runId,
 * so a task that ended up input-required is resumed by sending another message
 * that references the same taskId. The CheckpointFeature on the graph makes sure
 * a paused run survives even a restart.
 */
@Configuration
class A2aServerConfiguration {


    /**
     * Wrap the adoption graph in an A2A-speaking agent: parts in, artifacts out.
     * Defaults convert a single text part to the graph's String input, and the
     * ScheduledAdoption output to a JSON data-part artifact.
     * <p>
     * The ConvertingAgent is the top-level agent of an A2A run, so the checkpoint
     * feature (a run hook) is enabled here, not on the delegate. The delegate is
     * a plain agent over the same graph, so the HTTP flow in Adoptions and this
     * A2A flow can both checkpoint without fighting over the same feature.
     */
    @Bean
    Agent<List<Part<?>>, List<Artifact>> a2aAdoptionAgent(Graph<String, ScheduledAdoption> adoptionGraph) {
        GraphAgent<String, ScheduledAdoption> delegate = GraphAgent
                .builder(adoptionGraph)//
                .name("adoption-agent")//
                .build();
        return ConvertingAgent
                .builder(delegate)//
                .name("adoption-agent")//
                .description("adopts dogs from Pooch Palace: intake, screening, human approval and scheduling")//
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoints"))))//
                .build();
    }

    @Bean
    AgentExecutor a2aAgentExecutor(Agent<List<Part<?>>, List<Artifact>> a2aAdoptionAgent) {
        return new AgentExecutorAdapter(a2aAdoptionAgent);
    }

    @Bean
    AgentCard a2aAgentCard() {
        var url = "http://localhost:8080/";
        return AgentCard
                .builder()//
                .name("Pooch Palace Adoption Agent")//
                .description("take an adoption application, screen it, get it approved, and schedule a pickup")//
                .provider(new AgentProvider("Pooch Palace", "https://pooch.palace"))//
                .version("0.8.0")//
                .capabilities(AgentCapabilities.builder().streaming(false).pushNotifications(false).build())//
                .defaultInputModes(List.of("text/plain"))//
                .defaultOutputModes(List.of("application/json"))//
                .skills(List.of(AgentSkill
                        .builder()//
                        .id("adopt")//
                        .name("adopt a dog")//
                        .description("submit an adoption application and get it scheduled")//
                        .tags(List.of("dog", "adoption"))//
                        .build()))//
                .url(url)//
                .supportedInterfaces(List.of(new AgentInterface("JSONRPC", url)))//
                .build();
    }

}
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
import org.springframework.http.MediaType;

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
 *           -> the adoption graph
 * </pre>
 * The A2A contextId maps to the agent's sessionId and the A2A taskId to its runId,
 * so a task that ended up input-required is resumed by sending another message
 * that references the same taskId. The CheckpointFeature on the graph makes sure
 * a paused run survives even a restart.
 */
@Configuration
class A2aServerConfiguration {

    @Bean
    Agent<List<Part<?>>, List<Artifact>> a2aAdoptionAgent(
            Graph<String, ScheduledAdoption> delegate
    ) {
        var graphAgent = GraphAgent
                .builder(delegate)
                .build();
        return ConvertingAgent
                .builder(graphAgent)//
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoints"))))
                .build();
    }


    @Bean
    AgentExecutor agentExecutor(Agent<List<Part<?>>, List<Artifact>> a2aAdoptionAgent) {
        return new AgentExecutorAdapter(a2aAdoptionAgent);
    }

    @Bean
    AgentCard a2aAgentCard() {
        var url = "http://localhost:8080/";
        return AgentCard
                .builder()//
                .name("Pooch Palace Adoption Agent")//
                .description("find a dog to adopt, and schedule a pickup")//
                .provider(new AgentProvider("Pooch Palace", "https://pooch.palace"))//
                .version("0.8.0")//
                .capabilities(AgentCapabilities.builder().streaming(false).pushNotifications(false).build())//
                .defaultInputModes(List.of(MediaType.TEXT_PLAIN_VALUE))//
                .defaultOutputModes(List.of(MediaType.APPLICATION_JSON_VALUE))//
                .skills(List.of(AgentSkill
                        .builder()//
                        .id("adopt")//
                        .name("adopt a dog")//
                        .description("describe the dog you want, and get its pickup scheduled")//
                        .tags(List.of("dog", "adoption"))//
                        .build()))//
                .url(url)//
                .supportedInterfaces(List.of(new AgentInterface("JSONRPC", url)))//
                .build();
    }

}
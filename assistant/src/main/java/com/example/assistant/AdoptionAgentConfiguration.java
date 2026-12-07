package com.example.assistant;

import org.springframework.ai.agent.ExecutionContext;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.FileCheckpointStore;
import org.springframework.ai.agent.chatclient.ChatClientAgent;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.agent.serialization.SerializableStorage;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.graph.Graph;
import org.springframework.ai.mcp.ToolContextToMcpMetaConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.File;
import java.util.HashMap;

@Configuration
class AdoptionAgentConfiguration {


    // intake
    // clarify
    // automaticApprovals
    // humanApprovals
    // scheduling

    // state the run needs after a pause. it's saved with the checkpoints, so it survives a restart
    private static final SerializableStorage.Key<AdoptionApplication> APPLICATION =
            SerializableStorage.Key.of("application", AdoptionApplication.class);

    /**
     * A dedicated ChatClient for the intake step with RAG support only.
     * No session memory, no MCP tools — just vector-store context to help
     * extract a structured adoption application from the applicant's words.
     */
    @Bean
    ChatClient intakeChatClient(ChatClient.Builder builder, QuestionAnswerAdvisor qa) {
        return builder.clone()
                .defaultAdvisors(qa)
                .defaultSystem("""
                        extract the adoption application from what the applicant says.
                        use the context information to help identify the correct dog and details.
                        if the applicant did not clearly state something, leave that field null. never guess.
                        """)
                .build();
    }

    /**
     * The intake ChatClientAgent backed by the RAG-enabled ChatClient.
     * Takes the applicant's raw text and produces a typed AdoptionApplication.
     */
    @Bean
    ChatClientAgent<String, AdoptionApplication> intakeAgent(ChatClient intakeChatClient) {
        return ChatClientAgent
                .<String>builder(intakeChatClient)
                .outputType(AdoptionApplication.class)
                .build();
    }

    /**
     * A dedicated ChatClient for the scheduling step with the MCP scheduler tool only.
     * No RAG, no session memory — just the tool needed to book the pickup.
     */
    @Bean
    ChatClient schedulingChatClient(ChatClient.Builder builder,
                                    org.springframework.ai.tool.ToolCallbackProvider scheduler) {
        return builder.clone()
                .defaultTools(scheduler)
                .defaultSystem("""
                        you book dog adoption pickups using the scheduling tool.
                        schedule a pickup and reply with the pickup time.
                        """)
                .build();
    }

    /**
     * Nested agent runs put the in-process ExecutionContext into the tool context.
     * The default converter copies tool context into the MCP request's _meta, and
     * the ExecutionContext (with its parent chain) can't be serialized, so the tool
     * call fails and the model invents a pickup time. Keep it out of _meta.
     */
    @Bean
    ToolContextToMcpMetaConverter toolContextToMcpMetaConverter() {
        var delegate = ToolContextToMcpMetaConverter.defaultConverter();
        return toolContext -> {
            var meta = new HashMap<>(delegate.convert(toolContext));
            meta.values().removeIf(value -> value instanceof ExecutionContext);
            return meta;
        };
    }

    /**
     * The scheduling ChatClientAgent backed by the MCP-tool ChatClient.
     * Takes a String prompt and produces a ScheduledAdoption.
     */
    @Bean
    ChatClientAgent<String, ScheduledAdoption> schedulingAgent(ChatClient schedulingChatClient) {
        return ChatClientAgent
                .<String>builder(schedulingChatClient)
                .outputType(ScheduledAdoption.class)
                .build();
    }

    @Bean
    Graph<String, ScheduledAdoption> adoptionGraph(
            AdoptionsFlow flow,
            ChatClientAgent<String, AdoptionApplication> intakeAgent,
            ChatClientAgent<String, ScheduledAdoption> schedulingAgent) {

        // Intake: ChatClientAgent with RAG, wrapped to persist into storage for the clarify loop
        var intake = AgentNodes
                .builder("intake")
                .inputType(String.class)
                .outputType(AdoptionApplication.class)
                .action((questionFromUser, ctx) -> {
                    var application = intakeAgent.nestedResult(questionFromUser, ctx, "intake").output();
                    ctx.getRoot().getStorage().set(APPLICATION, application);
                    return application;
                })
                .build();
        // pause, and ask the applicant for whatever's missing
        var clarify = AgentNodes.interrupt("clarify",
                AdoptionApplication.class, String.class, flow::clarifyingQuestion);
        // ...then combine what we knew with their answer
        var clarified = AgentNodes
                .builder("clarified")//
                .inputType(String.class)//
                .outputType(String.class)//
                .action((answer, ctx) -> flow.clarify(ctx.getRoot().getStorage().get(APPLICATION), answer))//
                .build();
        var automaticApproval = AgentNodes //
                .builder("validation")//
                .inputType(AdoptionApplication.class)//
                .outputType(Screening.class)//
                .action((application, _) -> flow.screen(application))//
                .build();
        // ...then decide, from the screening and what the manager said
        var decision = AgentNodes//
                .builder("decision")//
                .inputType(Screening.class)//
                .outputType(Screening.class)//
                .action((screening, _) -> flow.approve(screening))//
                .build();
        // Scheduling: ChatClientAgent with MCP scheduler tool
        var scheduling = AgentNodes
                .builder("schedule")
                .inputType(Screening.class)
                .outputType(ScheduledAdoption.class)
                .action((screening, ctx) -> {
                    var prompt = "schedule a pickup of the dog with id %s for %s. reply with the pickup time."
                            .formatted(screening.dogId(), screening.application().applicant());
                    return schedulingAgent.nestedResult(prompt, ctx, "schedule").output();
                })
                .build();
        return Graph//
                .builder()//
                .inputType(String.class)//
                .outputType(ScheduledAdoption.class)//
                .build(g -> g
                        // cycle: intake -> (need more answers?) -> clarify -> intake
                        .edge(g.start, intake)//
                        .conditionalEdge(intake, clarify, application -> !application.complete())//
                        .edge(clarify, clarified)//
                        .edge(clarified, intake)//
                        // we have all the information, now we act on it
                        .conditionalEdge(intake, automaticApproval, AdoptionApplication::complete)//
                        .edge(automaticApproval, decision)//
                        .conditionalEdge(decision, scheduling, Screening::approved)//
                        .edge(scheduling, g.end));
    }

    /**
     * The agent driving the graph over HTTP, checkpointed: this is the top-level
     * agent of the run, so it may enable the checkpoint feature.
     */
    @Bean
    GraphAgent<String, ScheduledAdoption> adoptionAgent(Graph<String, ScheduledAdoption> adoptionGraph) {
        return GraphAgent
                .builder(adoptionGraph)//
                .name("adoption-agent")//
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoints"))))//
                .build();
    }


}


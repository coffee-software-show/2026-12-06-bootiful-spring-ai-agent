package com.example.assistant;

import org.springaicommunity.agent.tools.SkillsTool;
import org.springframework.ai.agent.ExecutionContext;
import org.springframework.ai.agent.chatclient.ChatClientAgent;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.FileCheckpointStore;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.document.Document;
import org.springframework.ai.graph.Graph;
import org.springframework.ai.mcp.ToolContextToMcpMetaConverter;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.function.Predicate;

@Configuration
class AdoptionAgentConfiguration {

    /**
     * Step one: find the dog. RAG over the dogs in the shelter (QuestionAnswerAdvisor)
     * plus the Pooch Palace skills (breed info) so the applicant can describe the dog
     * however they like and we still land on a concrete dog id.
     */
    @Bean
    ChatClient dogIdentificationChatClient(ToolCallback skillsTool, ChatClient.Builder builder, QuestionAnswerAdvisor qa) {
        return builder.clone()
                .defaultTools(skillsTool)
                .defaultAdvisors(qa)
                .defaultSystem("""
                        you help people find a dog to adopt at the Pooch Palace shelter.
                        the dogs available for adoption are in the context information. never invent dogs.
                        for general questions about pets, breeds, or why to adopt a cat or a dog,
                        always call the Skill tool to load the relevant skills first, and answer from what
                        they say, not from your general knowledge.
                        if exactly one dog in the context information matches what the person is looking for,
                        set id to that dog's id exactly as it appears in the context information, and in reply introduce the dog.
                        otherwise leave id null, and in reply describe the closest matching dogs (if any)
                        and ask a question that helps narrow it down to one.
                        """)
                .build();
    }

    @Bean
    ChatClientAgent<String, DogAdoptionSuggestion> dogIdentificationAgent(ChatClient dogIdentificationChatClient) {
        return ChatClientAgent
                .<String>builder(dogIdentificationChatClient)
                .outputType(DogAdoptionSuggestion.class)
                .build();
    }

    /**
     * A dedicated ChatClient for the scheduling step with the MCP scheduler tool only.
     * No RAG, no session memory - just the tool needed to book the pickup.
     */
    @Bean
    ChatClient schedulingChatClient(ChatClient.Builder builder, ToolCallbackProvider scheduler) {
        return builder
                .clone()
                .defaultTools(scheduler)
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

    // identify (rag + skills) -> no single dog yet? refine, and identify again -> schedule (mcp)
    @Bean
    Graph<String, ScheduledAdoption> adoptionGraph(
            DogRepository repository,
            ChatClientAgent<String, DogAdoptionSuggestion> dogIdentificationAgent,
            ChatClientAgent<String, ScheduledAdoption> schedulingAgent) {
        // the model suggests a dog, the database decides if it's real. models say 0 when they mean "none"
        Predicate<DogAdoptionSuggestion> found = suggestion ->
                suggestion.id() != null && repository.existsById(suggestion.id());
        // find the dog: lands on exactly one, or asks a narrowing question
        var identify = AgentNodes.subAgent("identify", dogIdentificationAgent);
        // no single dog yet: pause, show what we found, and search again with their answer
        var refine = AgentNodes.interrupt("refine",
                DogAdoptionSuggestion.class, String.class, DogAdoptionSuggestion::reply);
        // book the pickup with the scheduler's MCP tool
        var schedule = AgentNodes.subAgent("schedule", schedulingAgent);
        return Graph//
                .builder()//
                .inputType(String.class)//
                .outputType(ScheduledAdoption.class)//
                .build(g -> g
                        .edge(g.start, identify)//
                        // cycle: identify -> (no single dog yet?) -> refine -> identify
                        .conditionalEdge(identify, refine, found.negate())//
                        .edge(refine, identify)//
                        // we have a dog: turn the suggestion into the scheduler's prompt
                        .edge(identify, schedule, found, suggestion ->
                                "schedule a pickup of the dog with id %s. reply with the pickup time.".formatted(suggestion.id()))//
                        .edge(schedule, g.end));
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

    /**
     * Act 1, step 7: try each ChatClient in isolation.
     * The first query should name Prancer (id 45), found in the RAG context.
     * The second should call the scheduler's MCP tool and come back with a
     * pickup time three days out.
     */
    //    @Bean
    ApplicationRunner tryTheChatClients(ChatClient dogIdentificationChatClient,
                                        ChatClient schedulingChatClient) {
        return _ -> {
            // the identify client: skills + RAG
            IO.println(dogIdentificationChatClient
                    .prompt()
                    .user("do u have any neurotic dogs?")
                    .call()
                    .content());

            // the scheduling client: the MCP tool, nothing else
            IO.println(schedulingChatClient
                    .prompt()
                    .user("schedule a pickup of the dog with id 45. reply with the pickup time.")
                    .call()
                    .content());
        };
    }

    //    @Bean
    ApplicationRunner pgVectorInitialzation(VectorStore vectorStore,
                                            DogRepository repository) {
        return _ -> repository
                .findAll()
                .forEach(dog -> {
                    var dogument = new Document("id: %s, name: %s, description: %s".formatted(
                            dog.id(), dog.name(), dog.description()
                    ));
                    vectorStore.add(List.of(dogument));
                });
    }

    @Bean
    ToolCallback skillsTool() {
        return SkillsTool
                .builder()
                .addSkillsResource(new ClassPathResource("/META-INF/skills"))
                .build();
    }


    @Bean
    QuestionAnswerAdvisor questionAnswerAdvisor(VectorStore vectorStore) {
        return QuestionAnswerAdvisor
                .builder(vectorStore)
                // the shelter is small, and small embedding models rank descriptions like
                // "looks like a gremlin" poorly (prancer came 16th of 18), so hand the model
                // every candidate and let it do the matching
                .searchRequest(SearchRequest.builder().topK(20).build())
                .promptTemplate(new PromptTemplate(
                        """
                                {query}
                                
                                Context information is below, surrounded by ---------------------
                                
                                if there's no information, then consider skills or information in the prompt to answer it.
                                
                                ---------------------
                                {question_answer_context}
                                ---------------------       
                                """
                ))
                .build();
    }
}


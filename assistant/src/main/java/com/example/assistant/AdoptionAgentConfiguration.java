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
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.io.File;
import java.lang.annotation.*;
import java.time.Instant;
import java.util.List;
import java.util.function.Predicate;

record DogAdoptionSuggestion(Integer id, String reply) {
}

record ScheduledAdoption(int dogId, Instant when) {
}

@Qualifier
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE, ElementType.ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
@interface Identify {
}

@Qualifier
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE, ElementType.ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
@interface Schedule {
}

@Configuration
class AgentConfiguration {


    @Bean
    GraphAgent<String, ScheduledAdoption> graphAgent(Graph<String, ScheduledAdoption> graph) {
        return GraphAgent
                .builder(graph)
                .name("agent")
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoints"))))
                .build();
    }

    @Bean
    Graph<String, ScheduledAdoption> graph(
            DogRepository repository,
            @Identify ChatClientAgent<String, DogAdoptionSuggestion> identify,
            @Schedule ChatClientAgent<String, ScheduledAdoption> schedule) {
        var identifyAgent = AgentNodes.subAgent("identify", identify);
        var refine = AgentNodes.interrupt("refine", DogAdoptionSuggestion.class,
                String.class, DogAdoptionSuggestion::reply);
        var scheduleAgent = AgentNodes.subAgent("schedule", schedule);
        var found = (Predicate<DogAdoptionSuggestion>) das ->
                das.id() != null && repository.existsById(das.id());
        return Graph
                .builder()
                .inputType(String.class)
                .outputType(ScheduledAdoption.class)
                .build(g -> g
                        .edge(g.start, identifyAgent)
                        .conditionalEdge(identifyAgent, refine, found.negate())
                        .edge(refine, identifyAgent)
                        .edge(identifyAgent, scheduleAgent, found, das -> "schedule a pickup of the dog with id %s. reply with the pickup time.".formatted(das.id()))
                        .edge(scheduleAgent, g.end)
                );
    }

}

@Schedule
@Configuration
class ScheduleConfiguration {

    @Bean
    @Schedule
    ChatClientAgent<String, ScheduledAdoption> chatClientAgent(@Schedule ChatClient cc) {
        return ChatClientAgent
                .builder(cc)
                .outputType(ScheduledAdoption.class)
                .build();
    }

    @Bean
    @Schedule
    ChatClient scheduleChatClient(ToolCallbackProvider tcp, ChatClient.Builder builder) {
        return builder.clone()
                .defaultTools(tcp)
                .build();
    }
}

@Configuration
class IdentifyConfiguration {

    @Identify
    @Bean
    ChatClientAgent<String, DogAdoptionSuggestion> identifyChatClientAgent(
            @Identify ChatClient chatClient
    ) {
        return ChatClientAgent
                .builder(chatClient)
                .outputType(DogAdoptionSuggestion.class)
                .build();
    }


    @Bean
    @Identify
    ChatClient identifyChatClient(@Identify QuestionAnswerAdvisor qa,
                                  ToolCallback skillsTool,
                                  ChatClient.Builder builder) {
        return builder.clone()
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
                .defaultTools(skillsTool)
                .defaultAdvisors(qa)
                .build();
    }

    @Bean
    ToolContextToMcpMetaConverter toolContextToMcpMetaConverter() {
        var delegate = ToolContextToMcpMetaConverter.defaultConverter();
        return toolContext -> {
            var convert = delegate.convert(toolContext);
            convert.values().removeIf(o -> o instanceof ExecutionContext);
            return convert;
        };
    }

    @Bean
    ToolCallback skillsTool() {
        return SkillsTool
                .builder()
                .addSkillsResource(new ClassPathResource("/META-INF/skills"))
                .build();
    }

    @Identify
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

@Configuration
class AdoptionAgentConfiguration {

    // identify
    // refine
    // schedule


    //    @Bean
    ApplicationRunner pgVectorInitialzation(
            JdbcClient db,
            VectorStore vectorStore,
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


}


package com.example.adoptions;

import org.a2aproject.sdk.server.agentexecution.AgentExecutor;
import org.a2aproject.sdk.spec.*;
import org.springaicommunity.agent.tools.SkillsTool;
import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.ExecutionContext;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.a2a.server.AgentExecutorAdapter;
import org.springframework.ai.agent.a2a.server.ConvertingAgent;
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
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.annotation.Id;
import org.springframework.data.repository.ListCrudRepository;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.io.File;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

@SpringBootApplication
public class AdoptionsApplication {

    public static void main(String[] args) {
        SpringApplication.run(AdoptionsApplication.class, args);
    }
}

record DogAdoptionSuggestion(Integer id, String reply) {
}

record ScheduledAdoption(int dogId, Instant when) {
}


@Configuration
class A2aConfiguration {

    @Bean
    AgentCard a2aAgentCard() {
        return AgentCard
                .builder()
                .name("pooch palace adoption agent")
                .description("finds a dog at a Pooch Palace and schedules its pickup")
                .provider(new AgentProvider("Pooch Palace", "http://pooch.palace"))
                .version("0.0.1")
                .capabilities(AgentCapabilities.builder().pushNotifications(false).streaming(false).build())
                .defaultInputModes(List.of(MediaType.TEXT_PLAIN_VALUE))
                .defaultOutputModes(List.of(MediaType.APPLICATION_JSON_VALUE))
                .skills(List.of(AgentSkill.builder()
                        .name("schedule adoption")
                        .id("adoptions")
                        .description("describe the dog you want, and get its pickup scheduled")
                        .tags(List.of("dog", "adoption"))
                        .build()))
                .supportedInterfaces(List.of(
                        new AgentInterface("JSONRPC", "http://localhost:8080")
                ))
                .build();
    }

    @Bean
    AgentExecutor a2aAgentExecutor(Agent<List<Part<?>>, List<Artifact>> agent) {
        return new AgentExecutorAdapter(agent);
    }

    @Bean
    Agent<List<Part<?>>, List<Artifact>> a2aAdoptionsAgentAdapter(
            Graph<String, ScheduledAdoption> graph) {
        var graphAgent = GraphAgent
                .builder(graph)
                .build();
        return ConvertingAgent
                .builder(graphAgent)
                .name("adoptions")
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoints"))))
                .description("finds a dog at a Pooch Palace and schedules its pickup")
                .build();
    }

}

@Configuration
class AgentConfiguration {

    @Bean
    ToolContextToMcpMetaConverter toolContextToMcpMetaConverter() {
        var delegate = ToolContextToMcpMetaConverter.defaultConverter();
        return toolContext -> {
            var map = delegate.convert(toolContext);
            map.values().removeIf(o -> o instanceof ExecutionContext);
            return map;
        };
    }

    @Bean
    Graph<String, ScheduledAdoption> graph(
            DogRepository repository,
            ScheduleConfiguration scheduleConfiguration,
            IdentifyConfiguration identifyConfiguration) {

        var identify = AgentNodes.subAgent("identify", identifyConfiguration
                .identifyChatClientAgent(null));

        var schedule = AgentNodes.subAgent("schedule", scheduleConfiguration
                .scheduleChatClientAgent(null));

        var refine = AgentNodes.interrupt("refine", DogAdoptionSuggestion.class,
                String.class, DogAdoptionSuggestion::reply);

        var found = (Predicate<DogAdoptionSuggestion>) (das) ->
                das.id() != null && repository.existsById(das.id());

        return Graph
                .builder()
                .inputType(String.class)
                .outputType(ScheduledAdoption.class)
                .build(g -> g
                        .edge(g.start, identify)
                        .conditionalEdge(identify, refine, found.negate())
                        .edge(refine, identify)
                        .edge(identify, schedule, found, suggestion ->
                                "schedule a pick up of the dog with id " + suggestion.id() +
                                        ". reply with a pick up scheduled time.")
                        .edge(schedule, g.end)
                );
    }


    // start
    // identify
    // (refine)
    // schedule
    // end


}


@Controller
@ResponseBody
class AgentController {

    private final GraphAgent<String, ScheduledAdoption> agent;

    AgentController(Graph<String, ScheduledAdoption> agent) {
        this.agent = GraphAgent.builder(agent)
                .name("adoptions")
                .description("schedule an appointment to pick up or adopt a dog from a Pooch Palace location")
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoints"))))
                .build();
    }

    @GetMapping("/adoptions/{id}/answer")
    Map<String, Object> resume(@RequestParam String answer, @PathVariable String id) {
        try {
            var runId = new RunIdentification(id, id);
            var result = this.agent
                    .resumeResult(runId, answer)
                    .output();
            return Map.of("id", id, "application", result);
        }//
        catch (InteractionRequiredException e) {
            return Map.of("question", e.getPayload(), "id", id);
        }
    }

    @GetMapping("/adoptions")
    Map<String, Object> adoptions(@RequestParam String application) {
        var id = UUID.randomUUID().toString();
        try {
            var runId = new RunIdentification(id, id);
            var result = this.agent
                    .result(application, runId)
                    .output();
            return Map.of("id", id, "application", result);
        }//
        catch (InteractionRequiredException e) {
            return Map.of("question", e.getPayload(), "id", id);
        }
    }

}


interface DogRepository extends ListCrudRepository<Dog, Integer> {
}

record Dog(@Id int id, String name, String description) {
}

@Configuration
class IdentifyConfiguration {

    //   @Bean
    ApplicationRunner vectorStoreInit(VectorStore vectorStore, DogRepository repository) {
        return args -> repository.findAll().forEach(dog -> {
            var dogument = new Document("id: %s, name: %s, description: %s".formatted(dog.id(), dog.name(), dog.description()));
            vectorStore.add(List.of(dogument));
        });
    }

    @Bean
    ChatClientAgent<String, DogAdoptionSuggestion> identifyChatClientAgent(
            ChatClient identifyChatClient) {
        return ChatClientAgent
                .builder(identifyChatClient)
                .outputType(DogAdoptionSuggestion.class)
                .build();
    }

    @Bean
    QuestionAnswerAdvisor questionAnswerAdvisor(VectorStore vectorStore) {
        return QuestionAnswerAdvisor.builder(vectorStore).promptTemplate(new PromptTemplate("""
                {query}
                
                Context information is below, surrounded by ---------------------
                
                if there's no information, then consider skills or information in the prompt to answer it.
                
                ---------------------
                {question_answer_context}
                ---------------------
                """)).build();
    }

    @Bean
    ToolCallback skillsTool() {
        return SkillsTool.builder().addSkillsResource(new ClassPathResource("/META-INF/skills")).build();
    }

    @Bean
    ChatClient identifyChatClient(
            QuestionAnswerAdvisor questionAnswerAdvisor,
            ToolCallback skillsTool, ChatClient.Builder builder) {

        return builder.clone()
                .defaultTools(skillsTool)
                .defaultAdvisors(questionAnswerAdvisor)
                .defaultSystem("""
                        you're an assistant to help people find a dog to adopt at the Pooch Palace shelter.
                        the dogs available for adoption are in the context information. never invent dogs.
                        for general questions about pets, breeds, or why to adopt a cat or a dog,
                        always call the Skill tool to load the relevant skills first, and answer from what
                        they say, not from your general knowledge.
                        if exactly one dog in the context information matches what the person is looking for,
                        set id to that dog's id exactly as it appears in the context information, and in reply introduce the dog.
                        otherwise leave id null, and in reply describe the closest matching dogs (if any)
                        and ask a question that helps narrow it down to one.
                        """).build();
    }

    // todo: rag
    //

}

@Configuration
class ScheduleConfiguration {

    @Bean
    ChatClientAgent<String, ScheduledAdoption> scheduleChatClientAgent(
            ChatClient scheduleChatClient) {
        return ChatClientAgent
                .builder(scheduleChatClient)
                .outputType(ScheduledAdoption.class)
                .build();
    }

    @Bean
    ChatClient scheduleChatClient(
            ToolCallbackProvider scheduler,
            ChatClient.Builder builder) {
        return builder.clone()
                .defaultTools(scheduler)
                .build();
    }

}

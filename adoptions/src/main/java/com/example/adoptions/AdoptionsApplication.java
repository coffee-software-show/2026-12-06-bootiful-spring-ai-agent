package com.example.adoptions;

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
import org.springframework.ai.graph.Graph;
import org.springframework.ai.mcp.ToolContextToMcpMetaConverter;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.vectorstore.VectorStore;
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

    @Bean
    ToolContextToMcpMetaConverter toolContextToMcpMetaConverter() {
        var delegate = ToolContextToMcpMetaConverter.defaultConverter();
        return toolContext -> {
            var res = delegate.convert(toolContext);
            res.values().removeIf(x -> x instanceof ExecutionContext);
            return res;
        };
    }

}

interface DogRepository extends ListCrudRepository<Dog, Integer> {
}

record Dog(@Id int id, String name, String description) {
}

@Controller
@ResponseBody
class GraphController {

    private final GraphAgent<String, ScheduledAdoption> graph;

    GraphController(Graph<String, ScheduledAdoption> graph) {
        this.graph = GraphAgent
                .builder(graph)
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoint"))))
                .build();
    }

    @GetMapping("/adoptions/{id}/answer")
    Map<String, Object> answer(@RequestParam String answer, @PathVariable String id) {
        var rid = new RunIdentification(id, id);
        try {
            var result = this.graph.resumeResult(rid, answer).output();
            return Map.of("id", id, "application", result);
        } //
        catch (InteractionRequiredException ire) {
            return Map.of("id", id, "question", ire.getPayload());
        }
    }

    @GetMapping("/adoptions")
    Map<String, Object> adoption(@RequestParam String application) {
        var id = UUID.randomUUID().toString();
        var rid = new RunIdentification(id, id);
        try {
            var result = this.graph.result(application, rid).output();
            return Map.of("id", id, "application", result);
        } //
        catch (InteractionRequiredException ire) {
            return Map.of("id", id, "question", ire.getPayload());
        }
    }
}

@Configuration
class A2aConfiguration {

    @Bean
    Agent<List<Part<?>>, List<Artifact>> agent(Graph<String, ScheduledAdoption> adoptionGraph) {
        var graphAgent = GraphAgent
                .builder(adoptionGraph)
                .build();
        return ConvertingAgent
                .builder(graphAgent)
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("a2acheckpoints"))))
                .build();
    }

    @Bean
    AgentExecutorAdapter agentExecutorAdapter(Agent<List<Part<?>>, List<Artifact>> agent) {
        return new AgentExecutorAdapter(agent);
    }

    @Bean
    AgentCard agentCard() {
        var url = "http://localhost:8080";
        return AgentCard
                .builder()
                .version("0.0.1")
                .capabilities(AgentCapabilities.builder().streaming(false).pushNotifications(false).build())
                .defaultInputModes(List.of(MediaType.TEXT_PLAIN_VALUE))
                .defaultOutputModes(List.of(MediaType.APPLICATION_JSON_VALUE))
                .supportedInterfaces(List.of(new AgentInterface("JSONRPC", url)))
                .name("PoochPalace")
                .description("adopt a dog from PoochPalace")
                .url(url)
                .skills(List.of(AgentSkill.builder()
                        .id("adoptions")
                        .name("Adopt a Dog")
                        .description("Adopt a dog from PoochPalace")
                        .tags(List.of("dogs", "cats", "adoptions"))
                        .build()))
                .build();
    }

    // AgentCard
    // AgentExecutor
    // Agent<List<>Part<?>, List<>Artifact>>>

}

@Configuration
class GraphConfiguration {

    @Bean
    Graph<String, ScheduledAdoption> graph(DogRepository repository,
                                           IdentifyConfiguration identifyConfiguration,
                                           ScheduleConfiguration scheduleConfiguration) {
        var found = (Predicate<DogAdoptionSuggestion>) dogAdoptionSuggestion ->
                dogAdoptionSuggestion.dogId() != null && repository.existsById(dogAdoptionSuggestion.dogId());
        var identify = AgentNodes.subAgent("identify", identifyConfiguration.identifyChatClientAgent());
        var schedule = AgentNodes.subAgent("schedule", scheduleConfiguration.scheduleChatClientAgent());
        var refine = AgentNodes.interrupt("refine", DogAdoptionSuggestion.class, String.class, DogAdoptionSuggestion::reply);
        return Graph
                .builder()
                .inputType(String.class)
                .outputType(ScheduledAdoption.class)
                .build(g -> g
                        .edge(g.start, identify)
                        .conditionalEdge(identify, refine, found.negate())
                        .edge(identify, schedule, found, das -> "schedule an appointment to pick up dog ID #" + das.dogId())
                        .edge(schedule, g.end)
                        .edge(refine, identify));

    }
}

// graph -> node (agent) -> edges

record DogAdoptionSuggestion(Integer dogId, String reply) {
}

record ScheduledAdoption(int dogId, Instant when) {
}

@Configuration
class IdentifyConfiguration {


    @Bean
    QuestionAnswerAdvisor questionAnswerAdvisor(VectorStore vectorStore) {
        return QuestionAnswerAdvisor
                .builder(vectorStore)
                .promptTemplate(new PromptTemplate("""
                        {query}
                        
                        Context information is below, surrounded by ---------------------
                        
                        if there's no information, then consider skills or information in the prompt to answer it.
                        
                        ---------------------
                        {question_answer_context}
                        ---------------------
                        """))
                .build();
    }

    @Bean
    ToolCallback skillsTool() {
        return SkillsTool
                .builder()
                .addSkillsResource(new ClassPathResource("META-INF/skills"))
                .build();
    }

    @Bean
    ChatClientAgent<String, DogAdoptionSuggestion> identifyChatClientAgent() {
        return ChatClientAgent
                .builder(identifyChatClient(null, null, null))
                .outputType(DogAdoptionSuggestion.class)
                .build();
    }

    @Bean
    ChatClient identifyChatClient(
            ToolCallback skillsTool,
            QuestionAnswerAdvisor qa,
            ChatClient.Builder builder) {
        return builder.clone()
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
                        """)
                .defaultTools(skillsTool)
                .defaultAdvisors(qa)
                .build();
    }

}

@Configuration
class ScheduleConfiguration {

    @Bean
    ChatClientAgent<String, ScheduledAdoption> scheduleChatClientAgent() {
        return ChatClientAgent
                .builder(scheduleChatClient(null, null))
                .outputType(ScheduledAdoption.class)
                .build();
    }

    @Bean
    ChatClient scheduleChatClient(ChatClient.Builder b, ToolCallbackProvider scheduler) {
        return b.clone()
                .defaultTools(scheduler)
                .build();
    }

}


# Bootiful Spring AI: Pooch Palace

Pooch Palace is a dog shelter.
In this demo we build an assistant that helps people find a dog to adopt and then books the pickup.

The end goal is this multi-step flow:

```
start -> identify --(not one dog yet?)--> refine --> identify (again)
              |                                        |
               ----------------------------------------+
                          (exactly one dog found)
                                              |
                                              v
                                          scheduler -> end
```

A person describes the dog they want.
We **identify** the dog from the dogs actually in the shelter.
If it's not clear yet, we **refine**: the flow pauses, asks the human a question, and identifies again.
Once exactly one dog matches, we hand off to the **scheduler** and book the pickup. Done.

We build toward that flow in three acts:

1. **Two `ChatClient`s, in isolation.** Spring AI fundamentals: the first `ChatClient` learns the shelter's dogs with RAG and the breed knowledge with the Skills tool; the second gets a remote MCP tool for scheduling. We prove each one works on its own.
2. **An agent.** We wire those two `ChatClient`s into the flow above: a stateful, resumable agent with the new Spring AI Agent project (`spring-ai-agent`).
3. **A2A.** We expose the whole agent as an Agent2Agent (A2A) service any other agent can discover and call.

There are two Spring Boot applications:

| App | Port | What it does |
|-----|------|--------------|
| `scheduler` | 8081 | An MCP server with one tool: schedule a pickup |
| `assistant` | 8080 | The adoption assistant: RAG, skills, the agent, and the A2A endpoint |

---

## Act 0: Setup

You need:

* Java 25
* Docker
* An OpenAI API key in the `OPENAI_API_KEY` environment variable
* [`httpie`](https://httpie.io) and `jq` for `bin/script.sh`

Start PostgreSQL with pgvector.
It holds the dogs and the vector store.

```shell
docker run -d --name pgvector -p 5432:5432 \
  -e POSTGRES_DB=mydatabase -e POSTGRES_USER=myuser -e POSTGRES_PASSWORD=secret \
  pgvector/pgvector:pg16
```

(There's no named volume here: the data goes away when the container does, which is fine for a demo.)

Create and fill the `dog` table:

```sql
create table if not exists dog (
    id serial primary key,
    name text not null,
    description text not null,
    owner text,
    tolerates_cats boolean not null default false
);

insert into dog (id, name, description) values
    (1, 'Bella', 'A golden Poodle known for being calm.'),
    (45, 'Prancer', 'A demonic, neurotic, man hating, animal hating, children hating dogs that look like gremlins.'),
    (97, 'Rocky', 'A brown Chihuahua known for being protective.');
```

Both apps come from [start.spring.io](https://start.spring.io) on Spring Boot 4.2 and Spring AI 2.1.
Each pom imports `spring-ai-bom` 2.1.0 and `io.modelcontextprotocol.sdk:mcp-bom` 2.2.0 in `<dependencyManagement>`, so the Spring AI and MCP starter versions come from the BOM.

---

## Act 1: two `ChatClient`s, in isolation

Before any of the flow, we build the two pieces it runs on, one at a time:
a `ChatClient` that finds the dog, and a `ChatClient` that books the pickup.

### Step 1: the domain

Everything starts with plain Java records and a Spring Data repository.
See `assistant/src/main/java/com/example/assistant/Adoptions.java`.

```java
record Dog(@Id int id, boolean toleratesCats, String name, String description) {
}

interface DogRepository extends ListCrudRepository<Dog, Integer> {
}
```

Two more records describe what we want the model to give back to us.
Spring AI maps the model's response straight into these (structured output).

```java
// the model's turn in the dog search: what it says back, and the dog's id once we've landed on exactly one
record DogAdoptionSuggestion(Integer id, String reply) {
}

record ScheduledAdoption(int dogId, Instant when) {
}
```

### Step 2: the model and the first `ChatClient`

Add `spring-ai-starter-model-openai`.
Spring Boot auto-configures a `ChatClient.Builder` for us.
The `ChatClient` is the fluent, portable API we use to talk to any model.

Configuration lives in `assistant/src/main/resources/application.properties`.
The API key comes from the `OPENAI_API_KEY` environment variable.

Here's the first `ChatClient`, the one that will identify the dog.
For now it's just a system prompt; we hang more off it in a moment.

```java
@Bean
ChatClient dogIdentificationChatClient(ChatClient.Builder builder) {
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
            .build();
}
```

Note `builder.clone()`: each `ChatClient` gets its own copy of the builder, so tools and advisors don't leak between them.

### Step 3: teach it about the shelter: the Skills tool

The system prompt says "always call the Skill tool", so let's give it one.
Skills are folders with a `SKILL.md` that teach a model something on demand.
The model sees just the skill names and descriptions, and loads the full text only when it needs it.

Add two dependencies:

* `org.springaicommunity:spring-ai-agent-utils:0.13.0` gives us `SkillsTool`.
* `com.jamesward:pooch-palace:0.0.4` is a jar with skills in `META-INF/skills` (`pooch-palace/cats` and `pooch-palace/dogs`).

Skills ship in a jar, so you can version and share them like any other dependency.

```java
@Bean
ToolCallback skillsTool() {
    return SkillsTool
            .builder()
            .addSkillsResource(new ClassPathResource("/META-INF/skills"))
            .build();
}
```

The skills contain some deliberately made-up "facts".
If they show up in an answer, we know the model really loaded the skill instead of answering from its general knowledge.

Hang the tool off the `ChatClient`:

```java
@Bean
ChatClient dogIdentificationChatClient(ToolCallback skillsTool, ChatClient.Builder builder, QuestionAnswerAdvisor qa) {
    return builder.clone()
            .defaultTools(skillsTool)
            // ...system prompt as above
            .build();
}
```

### Step 4: teach it about *our* dogs: RAG with pgvector

The model knows nothing about the dogs in *our* shelter.
Retrieval augmented generation fixes that: we put the dogs in a vector store, and before each request we look up the relevant ones and stuff them into the prompt.

Add `spring-ai-starter-vector-store-pgvector` and `spring-ai-vector-store-advisor`, then let Spring AI create the schema:

```properties
spring.ai.vectorstore.pgvector.initialize-schema=true
```

**Ingest.** Turn each dog into a `Document` and add it to the `VectorStore`.
The `VectorStore` calls the embedding model for us.
This runs once at startup via an `ApplicationRunner`:

```java
@Bean
ApplicationRunner pgVectorInitialzation(VectorStore vectorStore, DogRepository repository) {
    return _ -> repository
            .findAll()
            .forEach(dog -> {
                var dogument = new Document("id: %s, name: %s, description: %s".formatted(
                        dog.id(), dog.name(), dog.description()));
                vectorStore.add(List.of(dogument));
            });
}
```

Run it once, then comment out the `@Bean` so we don't ingest duplicates on every restart.
(In the code it's already commented out.)

**Retrieve.** The `QuestionAnswerAdvisor` does the lookup on every request.
Advisors are interceptors around the call to the model.

```java
@Bean
QuestionAnswerAdvisor questionAnswerAdvisor(VectorStore vectorStore) {
    return QuestionAnswerAdvisor
            .builder(vectorStore)
            .searchRequest(SearchRequest.builder().topK(20).build())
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
```

The shelter is small, and small embedding models rank descriptions like "looks like a gremlin" poorly.
So we hand the model every candidate (`topK(20)`) and let it do the matching.

Add the advisor to the `ChatClient` and the first one is complete:

```java
@Bean
ChatClient dogIdentificationChatClient(ToolCallback skillsTool, ChatClient.Builder builder, QuestionAnswerAdvisor qa) {
    return builder.clone()
            .defaultTools(skillsTool)
            .defaultAdvisors(qa)
            .defaultSystem("""
                    // ...as before
                    """)
            .build();
}
```

### Step 5: the scheduler, an MCP server

Scheduling a pickup lives in a separate service, the `scheduler`.
It's a Spring AI MCP server (`spring-ai-starter-mcp-server-webmvc`) with one tool.
See `scheduler/src/main/java/com/example/scheduler/SchedulerApplication.java`.

```java
@Service
class Scheduler {

    @McpTool(description = "schedule an appointment to pick up or adopt a dog from a Pooch Palace location")
    Instant schedule(@McpToolParam int dogId) {
        var i = Instant.now().plus(3, ChronoUnit.DAYS);
        IO.println("scheduling " + dogId + " for " + i);
        return i;
    }
}
```

```properties
spring.ai.mcp.server.protocol=stateless
server.port=8081
```

Start it:

```shell
cd scheduler && ./mvnw spring-boot:run
```

### Step 6: the second `ChatClient`

Back in `assistant`, add `spring-ai-starter-mcp-client` and point it at the scheduler:

```properties
spring.ai.mcp.client.streamable-http.connections.scheduler.url=http://localhost:8081
```

Spring AI exposes every tool from every MCP connection as a `ToolCallbackProvider`.
The second `ChatClient` gets only that tool: no RAG, no skills, no system prompt.
It does exactly one job.

```java
@Bean
ChatClient schedulingChatClient(ChatClient.Builder builder, ToolCallbackProvider scheduler) {
    return builder
            .clone()
            .defaultTools(scheduler)
            .build();
}
```

### Step 7: try each one in isolation

No graph, no agent, no wiring yet.
An `ApplicationRunner` injects both `ChatClient`s, and we type queries straight against them.
This is the whole demo in miniature: one client finds dogs, the other books pickups.

```java
@Bean
ApplicationRunner tryTheChatClients(
        ChatClient dogIdentificationChatClient,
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
```

```shell
cd assistant && ./mvnw spring-boot:run
```

The first query should name Prancer (id 45), found in the RAG context, not invented.
The second should call the scheduler's tool and come back with a pickup time three days out.
Comment out the runner when you're done.

That's the fundamentals: a model, RAG, skills, and a remote tool over MCP.
Each one is just a bean.

> **Side note: observability.**
> Both apps also carry the Actuator and OpenTelemetry starters, so every model call is traced and metered.
> Open Grafana at `localhost:3000` and you'll see all the token usage from the calls we've made so far, sampled from those traces.

---

## Act 2: an agent with Spring AI Agent

Each `ChatClient` worked in isolation, and a single call is stateless and one-shot.
The flow we set out to build has steps, branches, loops, and sometimes has to stop and ask the human something.
That's what the new Spring AI Agent project gives us.

Add:

```xml
<dependency>
    <groupId>org.springframework.experimental.ai</groupId>
    <artifactId>spring-ai-agent</artifactId>
    <version>0.8.0</version>
</dependency>
<dependency>
    <groupId>org.springframework.experimental.ai</groupId>
    <artifactId>spring-ai-agent-checkpoint</artifactId>
    <version>0.8.0</version>
</dependency>
```

All of this lives in `assistant/src/main/java/com/example/assistant/AdoptionAgentConfiguration.java`.

### Step 8: turn each `ChatClient` into an agent

An `Agent<I, O>` takes an input and produces an output.
`ChatClientAgent` adapts a `ChatClient` into one, and maps the response into our record.

```java
@Bean
ChatClientAgent<String, DogAdoptionSuggestion> dogIdentificationAgent(ChatClient dogIdentificationChatClient) {
    return ChatClientAgent
            .<String>builder(dogIdentificationChatClient)
            .outputType(DogAdoptionSuggestion.class)
            .build();
}

@Bean
ChatClientAgent<String, ScheduledAdoption> schedulingAgent(ChatClient schedulingChatClient) {
    return ChatClientAgent
            .<String>builder(schedulingChatClient)
            .outputType(ScheduledAdoption.class)
            .build();
}
```

### Step 9: compose them in a graph

This is the flow from the top, as a graph:

```
start -> identify --(found one dog)--> schedule -> end
            ^   |
            |   +--(not yet)--> refine (ask the human)
            +-------------------------+
```

* `identify` is a sub-agent: the RAG and skills client from Act 1.
* `refine` is an **interrupt**: the run pauses, shows the human the model's reply, and waits for their answer.
* `schedule` is a sub-agent: the MCP client from Act 1.

```java
@Bean
Graph<String, ScheduledAdoption> adoptionGraph(
        DogRepository repository,
        ChatClientAgent<String, DogAdoptionSuggestion> dogIdentificationAgent,
        ChatClientAgent<String, ScheduledAdoption> schedulingAgent) {
    // the model suggests a dog, the database decides if it's real. models say 0 when they mean "none"
    Predicate<DogAdoptionSuggestion> found = suggestion ->
            suggestion.id() != null && repository.existsById(suggestion.id());
    var identify = AgentNodes.subAgent("identify", dogIdentificationAgent);
    var refine = AgentNodes.interrupt("refine",
            DogAdoptionSuggestion.class, String.class, DogAdoptionSuggestion::reply);
    var schedule = AgentNodes.subAgent("schedule", schedulingAgent);
    return Graph
            .builder()
            .inputType(String.class)
            .outputType(ScheduledAdoption.class)
            .build(g -> g
                    .edge(g.start, identify)
                    .conditionalEdge(identify, refine, found.negate())
                    .edge(refine, identify)
                    .edge(identify, schedule, found, suggestion ->
                            "schedule a pickup of the dog with id %s. reply with the pickup time.".formatted(suggestion.id()))
                    .edge(schedule, g.end));
}
```

Things worth pointing out:

* The **model suggests**, the **database decides**: `found` checks the id with the repository, not just the model's word.
* Edges are typed, and an edge can transform the value, like turning a `DogAdoptionSuggestion` into the scheduler's prompt.
* The cycle `identify -> refine -> identify` is an ordinary loop in the graph.

### Step 10: run the graph, with checkpoints

A `GraphAgent` runs the graph.
The `CheckpointFeature` saves the run's state at each step, so a run paused at `refine` can be resumed later, even after a restart.

```java
@Bean
GraphAgent<String, ScheduledAdoption> adoptionAgent(Graph<String, ScheduledAdoption> adoptionGraph) {
    return GraphAgent
            .builder(adoptionGraph)
            .name("adoption-agent")
            .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoints"))))
            .build();
}
```

### Step 11: a gotcha with nested agents and MCP

Nested agent runs put the in-process `ExecutionContext` into the tool context.
By default, Spring AI copies the tool context into the MCP request's `_meta`.
The `ExecutionContext` can't be serialized, the tool call fails, and the model happily invents a pickup time.
So we keep it out of `_meta`:

```java
@Bean
ToolContextToMcpMetaConverter toolContextToMcpMetaConverter() {
    var delegate = ToolContextToMcpMetaConverter.defaultConverter();
    return toolContext -> {
        var meta = new HashMap<>(delegate.convert(toolContext));
        meta.values().removeIf(value -> value instanceof ExecutionContext);
        return meta;
    };
}
```

NB: I've filed an issue for this. There's a similar issue too, covering this exact problem from a different angle.

### Step 12: drive it over HTTP

See `assistant/src/main/java/com/example/assistant/AdoptionController.java`.

* `GET /adoptions?application=...` starts a run.
* `GET /adoptions/{id}/answer?answer=...` resumes a paused run.

When the graph hits the `refine` interrupt, the agent throws `InteractionRequiredException`.
Its payload is the question for the human, and we return it with the run id.

```java
@GetMapping("/adoptions")
Map<String, Object> adopt(@RequestParam String application) {
    var id = UUID.randomUUID().toString();
    try {
        var output = this.adoptionAgent
                .result(application, new RunIdentification(id, id))
                .output();
        return Map.of("application", output, "id", id);
    }
    catch (InteractionRequiredException e) {
        return Map.of("question", e.getPayload(), "id", id);
    }
}

@GetMapping("/adoptions/{id}/answer")
Map<String, Object> answer(@PathVariable String id, @RequestParam String answer) {
    try {
        var output = this.adoptionAgent
                .resumeResult(new RunIdentification(id, id), answer)
                .output();
        return Map.of("application", output, "id", id);
    }
    catch (InteractionRequiredException e) {
        return Map.of("question", e.getPayload(), "id", id);
    }
}
```

### Step 13: try the whole flow

```shell
cd assistant && ./mvnw spring-boot:run
```

Then, in another terminal:

```shell
./bin/script.sh
```

The script walks the happy path:

1. "give me some good reasons to adopt a cat or a dog?" is answered from the **skills**, no dog is chosen yet, so the run pauses at `refine`.
2. "do u have any neurotic dogs?" resumes the run, **RAG** finds exactly one dog (Prancer, id 45), and the **MCP** scheduler books the pickup.

---

## Act 3: export the agent as an A2A service

MCP connects agents to tools.
A2A (Agent2Agent) connects agents to *other agents*.
An A2A service publishes an **agent card** that says what it does, and speaks a standard JSON-RPC protocol with tasks, messages, and artifacts.

You'll need the `a2a` CLI for this act.

### Step 14: dependencies

```xml
<dependency>
    <groupId>org.springframework.experimental.ai</groupId>
    <artifactId>spring-ai-agent-a2a-server</artifactId>
    <version>0.8.0</version>
</dependency>
<dependency>
    <groupId>org.springaicommunity</groupId>
    <artifactId>spring-ai-a2a-server-autoconfigure</artifactId>
    <version>0.4.0</version>
</dependency>
```

The autoconfiguration brings the HTTP transport, JSON-RPC handlers, the task store, and the event wiring.
We contribute just two beans: an `AgentExecutor` and an `AgentCard`.
All of it lives in `assistant/src/main/java/com/example/assistant/A2aServerConfiguration.java`.

```
POST /              -> MessageController (A2A v0.3 + v1.0 JSON-RPC)
  -> DefaultRequestHandler (task lifecycle, event queues)
    -> AgentExecutorAdapter (spring-ai-agent-a2a-server)
      -> ConvertingAgent (A2A parts <-> domain types)
        -> the adoption graph
```

### Step 15: adapt the agent to A2A

A2A speaks in `Part`s in and `Artifact`s out.
`ConvertingAgent` wraps our graph agent and converts: a text part becomes the graph's `String` input, and the `ScheduledAdoption` becomes a JSON data-part artifact.

```java
@Bean
Agent<List<Part<?>>, List<Artifact>> a2aAdoptionAgent(Graph<String, ScheduledAdoption> adoptionGraph) {
    GraphAgent<String, ScheduledAdoption> delegate = GraphAgent
            .builder(adoptionGraph)
            .name("adoption-agent")
            .build();
    return ConvertingAgent
            .builder(delegate)
            .name("adoption-agent")
            .description("finds a dog at Pooch Palace and schedules its pickup")
            .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoints"))))
            .build();
}

@Bean
AgentExecutor a2aAgentExecutor(Agent<List<Part<?>>, List<Artifact>> a2aAdoptionAgent) {
    return new AgentExecutorAdapter(a2aAdoptionAgent);
}
```

Same graph, new front door.
The `ConvertingAgent` is the top-level agent of an A2A run, so the checkpoint feature goes on it, not on the delegate.

The mapping to A2A concepts falls out naturally:

* A2A `contextId` is the agent's session id.
* A2A `taskId` is the agent's run id.
* Our `refine` interrupt becomes the A2A task state `INPUT_REQUIRED`.
* Sending another message with the same `taskId` resumes the run.

### Step 16: the agent card

The card is how other agents discover us, at `/.well-known/agent-card.json`.

```java
@Bean
AgentCard a2aAgentCard() {
    var url = "http://localhost:8080/";
    return AgentCard
            .builder()
            .name("Pooch Palace Adoption Agent")
            .description("find a dog to adopt, and schedule a pickup")
            .provider(new AgentProvider("Pooch Palace", "https://pooch.palace"))
            .version("0.8.0")
            .capabilities(AgentCapabilities.builder().streaming(false).pushNotifications(false).build())
            .defaultInputModes(List.of("text/plain"))
            .defaultOutputModes(List.of("application/json"))
            .skills(List.of(AgentSkill
                    .builder()
                    .id("adopt")
                    .name("adopt a dog")
                    .description("describe the dog you want, and get its pickup scheduled")
                    .tags(List.of("dog", "adoption"))
                    .build()))
            .url(url)
            .supportedInterfaces(List.of(new AgentInterface("JSONRPC", url)))
            .build();
}
```

### Step 17: configuration

```properties
# no auth provider in this demo, so fail-open on task operations (default is fail-closed)
a2a.authorization.required=false
# LLM calls can be slow; the default 30s blocking timeout cuts the run short
a2a.blocking.agent.timeout.seconds=300
```

### Step 18: call it with the `a2a` CLI

Install the CLI:

```shell
brew tap a2aproject/a2a-cli https://github.com/a2aproject/a2a-cli
brew install a2a
```

Look at the card:

```shell
a2a card get http://localhost:8080/.well-known/agent-card.json
```

Run the same happy path as before, this time over A2A:

```shell
./bin/a2a_cli_demo.sh
```

1. The first message returns a task in state `INPUT_REQUIRED`, with the skills-sourced answer as the status message.
2. The second message references the same `taskId` and `contextId`, and the task ends `COMPLETED` with a `ScheduledAdoption` artifact for Prancer (dog 45).

Or chat with it interactively:

```shell
a2a chat -a http://localhost:8080/.well-known/agent-card.json
```

---

## Recap

* **Spring AI** gives us the building blocks: `ChatClient`, RAG with the `QuestionAnswerAdvisor`, skills with `SkillsTool`, and remote tools over MCP. We built two `ChatClient`s and proved each works in isolation.
* **Spring AI Agent** composes them into the flow we wanted from the start: a typed graph with loops, human-in-the-loop interrupts, and checkpoints.
* **A2A** puts that same agent on the network, so any other agent can discover it and hand it work.
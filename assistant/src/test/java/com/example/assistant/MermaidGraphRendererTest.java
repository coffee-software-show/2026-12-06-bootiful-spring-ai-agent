package com.example.assistant;

import org.junit.jupiter.api.Test;
import org.springframework.ai.graph.Graph;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.Resource;
import org.springframework.util.FileCopyUtils;

import java.io.ByteArrayInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

@SpringBootTest
class MermaidGraphRendererTest {

    @Test
    void mermaid(@Autowired Graph<?, ?> graph,
                 @Value("file://${HOME}/Desktop/graph.mmd") Resource resource) throws Exception {
        var mermaid = MermaidGraphRenderer.toMermaid(graph);
        IO.println("mermaid: " + mermaid);
        try (var sos = new ByteArrayInputStream(mermaid.getBytes(StandardCharsets.UTF_8));
             var fos = new FileOutputStream(resource.getFile())) {
            FileCopyUtils.copy(sos, fos);
        }
    }
}
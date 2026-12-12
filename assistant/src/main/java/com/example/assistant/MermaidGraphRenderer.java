package com.example.assistant;


import org.springframework.ai.graph.Edge;
import org.springframework.ai.graph.Graph;
import org.springframework.ai.graph.Node;
import org.springframework.util.Assert;
import org.springframework.util.ReflectionUtils;

import java.util.*;


/**
 * Renders a {@link org.springframework.ai.graph.Graph} as a <a href="https://mermaid.js.org/syntax/flowchart.html">
 * Mermaid</a> {@code flowchart} definition at runtime, without requiring any change to
 * the graph library itself.
 *
 * @author Josh Long
 *
 */
public abstract class MermaidGraphRenderer {

    /**
     * Words that Mermaid's flowchart parser treats as keywords and so cannot be used as
     * bare node IDs (matched case-insensitively).
     */
    private static final Set<String> RESERVED_WORDS = Set.of("end", "graph", "flowchart",
            "flowchart-elk", "subgraph", "style", "linkstyle", "classdef", "class", "click",
            "call", "href", "callback", "default", "direction", "interpolate", "accdescr",
            "acctitle", "td", "tb", "bt", "lr", "rl", "o", "x");

    public static String toMermaid(Graph<?, ?> graph) {
        Assert.notNull(graph, "the Graph mustn be null");

        @SuppressWarnings("unchecked")
        var nodes = (Map<String, Node<?, ?>>) readField(graph, "nodes");

        @SuppressWarnings("unchecked")
        var edges = (Map<Node<?, ?>, List<Edge<?, ?>>>) readField(graph, "edges");

        var start = graph.getStartNode();
        var end = graph.getEndNode();

        var ids = assignIds(nodes.values(), start, end);
        var sb = new StringBuilder("flowchart TD\n");
        sb.append('\t').append(pseudoNodeShape(start, ids)).append('\n');
        sb.append('\t').append(pseudoNodeShape(end, ids)).append('\n');
        for (var node : nodes.values()) {
            if (node != start && node != end) {
                sb.append('\t').append(nodeShape(node, ids)).append('\n');
            }
        }
        for (var entry : edges.entrySet()) {
            for (var edge : entry.getValue()) {
                var conditional = !isUnconditional(edge);
                sb.append('\t')
                        .append(endpointShape(edge.getSource(), start, end, ids))
                        .append(conditional ? " -.-> " : " --> ")
                        .append(endpointShape(edge.getDestination(), start, end, ids))
                        .append('\n');
            }
        }
        for (var node : nodes.values()) {
            if (node != start && node != end && !edges.containsKey(node)) {
                sb.append('\t')
                        .append(endpointShape(node, start, end, ids))
                        .append(" --> ")
                        .append(endpointShape(end, start, end, ids))
                        .append('\n');
            }
        }
        return sb.toString();
    }


    private static boolean isUnconditional(Edge<?, ?> edge) {
        return readField(edge, "condition") == null;
    }

    private static Map<Node<?, ?>, String> assignIds(Iterable<Node<?, ?>> nodes, Node<?, ?> start,
                                                     Node<?, ?> end) {
        var ids = new IdentityHashMap<Node<?, ?>, String>();
        var used = new HashSet<String>();
        for (var node : List.of(start, end)) {
            ids.computeIfAbsent(node, n -> uniqueId(n.getName(), used));
        }
        for (var node : nodes) {
            ids.computeIfAbsent(node, n -> uniqueId(n.getName(), used));
        }
        return ids;
    }

    private static String uniqueId(String name, Set<String> used) {
        var base = (name == null ? "" : name).replaceAll("[^A-Za-z0-9_]", "_");
        if (base.isEmpty()) {
            base = "node";
        }
        var candidate = base;
        var counter = 1;
        while (RESERVED_WORDS.contains(candidate.toLowerCase(Locale.ROOT))
                || used.contains(candidate.toLowerCase(Locale.ROOT))) {
            candidate = base + counter++;
        }
        used.add(candidate.toLowerCase(Locale.ROOT));
        return candidate;
    }

    private static String endpointShape(
            Node<?, ?> node, Node<?, ?> start, Node<?, ?> end,
            Map<Node<?, ?>, String> ids) {
        return (node == start || node == end) ? pseudoNodeShape(node, ids) : nodeShape(node, ids);
    }

    private static String nodeShape(Node<?, ?> node, Map<Node<?, ?>, String> ids) {
        return ids.get(node) + "[\"" + label(node) + "\"]";
    }

    private static String label(Node<?, ?> node) {
        return node.getName().replace("\"", "#quot;");
    }

    @SuppressWarnings("unchecked")
    private static <T> T readField(Object c, String fieldName) {
        try {
            var field = ReflectionUtils.findField(c.getClass(), fieldName);
            ReflectionUtils.makeAccessible(field);
            return (T) field.get(c);
        }//
        catch (ReflectiveOperationException ex) {
            throw new IllegalArgumentException("Could not read field '" + fieldName + "' of " + c.getClass().getName(), ex);
        }
    }

    private static String pseudoNodeShape(Node<?, ?> node, Map<Node<?, ?>, String> ids) {
        return ids.get(node) + "((\"" + label(node) + "\"))";
    }


}

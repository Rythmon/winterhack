package com.blanketrun.client;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

public interface PythonLambdaInvoker {

    JsonNode invokeOptimizer(Map<String, Object> payload);

    JsonNode invokeClusterAssigner(Map<String, Object> payload);

    JsonNode invokeBackorderSweeper(Map<String, Object> payload);
}

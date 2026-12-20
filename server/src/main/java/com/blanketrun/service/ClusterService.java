package com.blanketrun.service;

import com.blanketrun.client.PythonLambdaInvoker;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ClusterService {

    private final PythonLambdaInvoker lambdaInvoker;

    public ClusterService(PythonLambdaInvoker lambdaInvoker) {
        this.lambdaInvoker = lambdaInvoker;
    }

    public JsonNode assignShelterCluster(String shelterId, Map<String, Object> options) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action", "ASSIGN_SHELTER");
        payload.put("shelterId", shelterId);
        if (options != null) {
            copyIfPresent(options, payload, "clusterRadiusKm");
            copyIfPresent(options, payload, "maxSheltersPerCluster");
            copyIfPresent(options, payload, "clusterIdPrefix");
            copyIfPresent(options, payload, "dryRun");
        }
        return lambdaInvoker.invokeClusterAssigner(payload);
    }

    public JsonNode reclusterAll(boolean dryRun, Map<String, Object> options) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action", "RECLUSTER_ALL");
        payload.put("dryRun", dryRun);
        if (options != null) {
            copyIfPresent(options, payload, "clusterRadiusKm");
            copyIfPresent(options, payload, "maxSheltersPerCluster");
            copyIfPresent(options, payload, "clusterIdPrefix");
        }
        return lambdaInvoker.invokeClusterAssigner(payload);
    }

    public JsonNode refreshRouteCache(List<String> clusterIds) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action", "REFRESH_ROUTE_CACHE");
        if (clusterIds != null && !clusterIds.isEmpty()) {
            payload.put("clusterIds", clusterIds);
        }
        return lambdaInvoker.invokeClusterAssigner(payload);
    }

    public JsonNode runSweeper(boolean dryRun, Long nowEpoch) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action", "SWEEP_AND_ALERT");
        payload.put("dryRun", dryRun);
        if (nowEpoch != null) {
            payload.put("nowEpoch", nowEpoch);
        }
        return lambdaInvoker.invokeBackorderSweeper(payload);
    }

    private static void copyIfPresent(Map<String, Object> src, Map<String, Object> dst, String key) {
        Object val = src.get(key);
        if (val != null) {
            dst.put(key, val);
        }
    }
}

package com.blanketrun.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "blanketrun.lambdas")
public class PythonLambdaProperties {

    /** Integration mode: {@code aws}, {@code rie}, or {@code disabled}. */
    private String mode = "rie";
    private String optimizerFunctionName = "blanket-run-optimizer";
    private String clusterAssignerFunctionName = "blanket-run-cluster-assigner";
    private String backorderSweeperFunctionName = "blanket-run-backorder-sweeper";
    private String optimizerRieUrl = "http://localhost:9001/2015-03-31/functions/function/invocations";
    private String clusterAssignerRieUrl = "http://localhost:9002/2015-03-31/functions/function/invocations";
    private String backorderSweeperRieUrl = "http://localhost:9003/2015-03-31/functions/function/invocations";
    private int timeoutSeconds = 20;

    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = mode; }

    public String getOptimizerFunctionName() { return optimizerFunctionName; }
    public void setOptimizerFunctionName(String optimizerFunctionName) { this.optimizerFunctionName = optimizerFunctionName; }

    public String getClusterAssignerFunctionName() { return clusterAssignerFunctionName; }
    public void setClusterAssignerFunctionName(String clusterAssignerFunctionName) { this.clusterAssignerFunctionName = clusterAssignerFunctionName; }

    public String getBackorderSweeperFunctionName() { return backorderSweeperFunctionName; }
    public void setBackorderSweeperFunctionName(String backorderSweeperFunctionName) { this.backorderSweeperFunctionName = backorderSweeperFunctionName; }

    public String getOptimizerRieUrl() { return optimizerRieUrl; }
    public void setOptimizerRieUrl(String optimizerRieUrl) { this.optimizerRieUrl = optimizerRieUrl; }

    public String getClusterAssignerRieUrl() { return clusterAssignerRieUrl; }
    public void setClusterAssignerRieUrl(String clusterAssignerRieUrl) { this.clusterAssignerRieUrl = clusterAssignerRieUrl; }

    public String getBackorderSweeperRieUrl() { return backorderSweeperRieUrl; }
    public void setBackorderSweeperRieUrl(String backorderSweeperRieUrl) { this.backorderSweeperRieUrl = backorderSweeperRieUrl; }

    public int getTimeoutSeconds() { return timeoutSeconds; }
    public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
}

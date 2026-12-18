package com.blanketrun.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProviderChain;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.ProcessCredentialsProvider;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/**
 * Configures both the low-level {@link DynamoDbClient} (for transactions and atomic expressions)
 * and the {@link DynamoDbEnhancedClient} (for POJO-mapped repository operations).
 */
@Configuration
@EnableConfigurationProperties(DynamoDbProperties.class)
public class DynamoDbConfig {

    @Bean
    public DynamoDbClient dynamoDbClient(DynamoDbProperties properties) {
        return DynamoDbClient.builder()
                .region(Region.of(properties.getRegion()))
                .credentialsProvider(resolveCredentialsProvider(properties.getProfile()))
                .build();
    }

    @Bean
    public DynamoDbEnhancedClient dynamoDbEnhancedClient(DynamoDbClient dynamoDbClient) {
        return DynamoDbEnhancedClient.builder()
                .dynamoDbClient(dynamoDbClient)
                .build();
    }

    /**
     * Resolves AWS credentials without hardcoding secrets.
     *
     * <p>When {@code aws.profile} is blank (e.g., production), delegates to
     * {@link DefaultCredentialsProvider} (IAM role / environment). When {@code aws.profile} is
     * configured locally, tries {@link ProfileCredentialsProvider} first and falls back to
     * {@link ProcessCredentialsProvider} invoking {@code aws configure export-credentials} so
     * {@code aws login} browser sessions work seamlessly with AWS SDK 2.25.60.
     */
    private AwsCredentialsProvider resolveCredentialsProvider(String profile) {
        if (profile == null || profile.trim().isEmpty()) {
            return DefaultCredentialsProvider.create();
        }
        String trimmedProfile = profile.trim();
        String awsCli = resolveAwsCliExecutable();
        ProcessCredentialsProvider processProvider = ProcessCredentialsProvider.builder()
                .command(Arrays.asList(
                        awsCli,
                        "configure",
                        "export-credentials",
                        "--profile",
                        trimmedProfile,
                        "--format",
                        "process"
                ))
                .build();

        return AwsCredentialsProviderChain.of(
                ProfileCredentialsProvider.create(trimmedProfile),
                processProvider
        );
    }

    private String resolveAwsCliExecutable() {
        Path localBinAws = Paths.get(System.getProperty("user.home"), ".local", "bin", "aws");
        if (Files.isExecutable(localBinAws)) {
            return localBinAws.toAbsolutePath().toString();
        }
        return "aws";
    }
}

package com.blanketrun.lambda;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.DynamodbEvent;
import com.amazonaws.services.lambda.runtime.events.StreamsEventResponse;
import com.amazonaws.services.lambda.runtime.events.models.dynamodb.StreamRecord;
import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.repository.ClaimRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.service.ClaimReviewService;
import com.blanketrun.service.ShelterRequestStreamProcessor;
import com.blanketrun.service.ShelterRequestStreamRecord;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * AWS Lambda entry point for {@code BlanketRun_ShelterRequests} DynamoDB Streams.
 *
 * <p>Uses lightweight static initialization with {@link DefaultCredentialsProvider} (Lambda
 * execution role) and avoids starting Spring Boot, Tomcat, or {@code ClaimExpiryScheduler}.
 */
public class ShelterRequestStreamLambdaHandler
        implements RequestHandler<DynamodbEvent, StreamsEventResponse> {

    private static final Logger log = LoggerFactory.getLogger(ShelterRequestStreamLambdaHandler.class);
    private static final String DEFAULT_REGION = "ap-southeast-2";

    private static volatile ShelterRequestStreamProcessor sharedProcessor;

    private final ShelterRequestStreamProcessor processor;

    public ShelterRequestStreamLambdaHandler() {
        this(getOrCreateProcessor());
    }

    ShelterRequestStreamLambdaHandler(ShelterRequestStreamProcessor processor) {
        this.processor = processor;
    }

    private static ShelterRequestStreamProcessor getOrCreateProcessor() {
        if (sharedProcessor == null) {
            synchronized (ShelterRequestStreamLambdaHandler.class) {
                if (sharedProcessor == null) {
                    sharedProcessor = buildProcessor();
                }
            }
        }
        return sharedProcessor;
    }

    private static ShelterRequestStreamProcessor buildProcessor() {
        String region = firstNonBlank(
                System.getenv("AWS_REGION"),
                System.getenv("AWS_DEFAULT_REGION"),
                DEFAULT_REGION
        );

        DynamoDbProperties properties = new DynamoDbProperties();
        properties.setRegion(region);
        properties.getDynamodb().getTables().setCollectionPoints(
                firstNonBlank(System.getenv("COLLECTION_POINTS_TABLE"), "BlanketRun_CollectionPoints"));
        properties.getDynamodb().getTables().setStock(
                firstNonBlank(System.getenv("STOCK_TABLE"), "BlanketRun_Stock"));
        properties.getDynamodb().getTables().setShelters(
                firstNonBlank(System.getenv("SHELTERS_TABLE"), "BlanketRun_Shelters"));
        properties.getDynamodb().getTables().setShelterRequests(
                firstNonBlank(System.getenv("SHELTER_REQUESTS_TABLE"), "BlanketRun_ShelterRequests"));
        properties.getDynamodb().getTables().setClaims(
                firstNonBlank(System.getenv("CLAIMS_TABLE"), "BlanketRun_Claims"));
        properties.getDynamodb().getTables().setStockLedger(
                firstNonBlank(System.getenv("STOCK_LEDGER_TABLE"), "BlanketRun_StockLedger"));

        DynamoDbClient dynamoDbClient = DynamoDbClient.builder()
                .region(Region.of(region))
                .credentialsProvider(DefaultCredentialsProvider.create())
                .build();

        DynamoDbEnhancedClient enhancedClient = DynamoDbEnhancedClient.builder()
                .dynamoDbClient(dynamoDbClient)
                .build();

        ShelterRequestRepository shelterRequestRepository =
                new ShelterRequestRepository(enhancedClient, properties);
        ClaimRepository claimRepository =
                new ClaimRepository(enhancedClient, properties);
        ClaimReviewService claimReviewService = new ClaimReviewService(
                dynamoDbClient, properties, claimRepository, shelterRequestRepository);

        log.info("Initialized ShelterRequestStreamLambdaHandler for region={} shelterRequestsTable={} claimsTable={}",
                region,
                properties.getDynamodb().getTables().getShelterRequests(),
                properties.getDynamodb().getTables().getClaims());

        return new ShelterRequestStreamProcessor(claimReviewService);
    }

    @Override
    public StreamsEventResponse handleRequest(DynamodbEvent event, Context context) {
        if (event == null || event.getRecords() == null || event.getRecords().isEmpty()) {
            return StreamsEventResponse.builder()
                    .withBatchItemFailures(Collections.emptyList())
                    .build();
        }

        String awsRequestId = context != null ? context.getAwsRequestId() : "local";
        List<ShelterRequestStreamRecord> convertedRecords = new ArrayList<>(event.getRecords().size());
        Set<String> failedIdentifiers = new LinkedHashSet<>();

        for (DynamodbEvent.DynamodbStreamRecord raw : event.getRecords()) {
            if (raw == null) {
                log.warn("Encountered null DynamodbStreamRecord in requestId={}", awsRequestId);
                continue;
            }
            StreamRecord streamRecord = raw.getDynamodb();
            String sequenceNumber = streamRecord != null ? streamRecord.getSequenceNumber() : null;
            String failureIdentifier = sequenceNumber != null ? sequenceNumber : raw.getEventID();

            if (streamRecord == null || sequenceNumber == null || sequenceNumber.trim().isEmpty()) {
                log.error("Malformed DynamoDB stream record (missing streamRecord or sequenceNumber) eventId={} requestId={}",
                        raw.getEventID(), awsRequestId);
                if (failureIdentifier != null && !failureIdentifier.trim().isEmpty()) {
                    failedIdentifiers.add(failureIdentifier);
                }
                continue;
            }

            try {
                Map<String, AttributeValue> oldImage = convertImage(streamRecord.getOldImage());
                Map<String, AttributeValue> newImage = convertImage(streamRecord.getNewImage());
                convertedRecords.add(new ShelterRequestStreamRecord(
                        raw.getEventID(),
                        sequenceNumber,
                        raw.getEventName(),
                        oldImage,
                        newImage
                ));
            } catch (Exception ex) {
                log.error("Failed converting stream record eventId={} seq={} requestId={}: {}",
                        raw.getEventID(), sequenceNumber, awsRequestId, ex.getMessage(), ex);
                failedIdentifiers.add(failureIdentifier);
            }
        }

        ShelterRequestStreamProcessor.StreamProcessingResult result =
                processor.processRecords(convertedRecords);

        if (result.getFailedSequenceNumbers() != null) {
            failedIdentifiers.addAll(result.getFailedSequenceNumbers());
        }

        List<StreamsEventResponse.BatchItemFailure> batchItemFailures = new ArrayList<>(failedIdentifiers.size());
        for (String identifier : failedIdentifiers) {
            batchItemFailures.add(StreamsEventResponse.BatchItemFailure.builder()
                    .withItemIdentifier(identifier)
                    .build());
        }

        log.info("Processed DynamoDB stream batch requestId={} totalRaw={} converted={} triggered={} flagged={} failures={}",
                awsRequestId,
                event.getRecords().size(),
                result.getProcessedCount(),
                result.getTriggeredCount(),
                result.getFlaggedClaimsCount(),
                batchItemFailures.size());

        return StreamsEventResponse.builder()
                .withBatchItemFailures(batchItemFailures)
                .build();
    }

    static Map<String, AttributeValue> convertImage(
            Map<String, com.amazonaws.services.lambda.runtime.events.models.dynamodb.AttributeValue> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, AttributeValue> target = new LinkedHashMap<>(source.size());
        for (Map.Entry<String, com.amazonaws.services.lambda.runtime.events.models.dynamodb.AttributeValue> entry
                : source.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                target.put(entry.getKey(), convertAttributeValue(entry.getValue()));
            }
        }
        return target;
    }

    static AttributeValue convertAttributeValue(
            com.amazonaws.services.lambda.runtime.events.models.dynamodb.AttributeValue src) {
        if (src == null) {
            return null;
        }
        AttributeValue.Builder builder = AttributeValue.builder();
        if (src.getS() != null) {
            return builder.s(src.getS()).build();
        }
        if (src.getN() != null) {
            return builder.n(src.getN()).build();
        }
        if (src.getBOOL() != null) {
            return builder.bool(src.getBOOL()).build();
        }
        if (Boolean.TRUE.equals(src.getNULL())) {
            return builder.nul(true).build();
        }
        if (src.getM() != null) {
            return builder.m(convertImage(src.getM())).build();
        }
        if (src.getL() != null) {
            List<AttributeValue> list = new ArrayList<>(src.getL().size());
            for (com.amazonaws.services.lambda.runtime.events.models.dynamodb.AttributeValue item : src.getL()) {
                list.add(convertAttributeValue(item));
            }
            return builder.l(list).build();
        }
        if (src.getSS() != null) {
            return builder.ss(src.getSS()).build();
        }
        if (src.getNS() != null) {
            return builder.ns(src.getNS()).build();
        }
        if (src.getBS() != null) {
            List<SdkBytes> bytesList = new ArrayList<>(src.getBS().size());
            for (ByteBuffer buf : src.getBS()) {
                bytesList.add(SdkBytes.fromByteBuffer(buf.asReadOnlyBuffer()));
            }
            return builder.bs(bytesList).build();
        }
        throw new IllegalArgumentException("Unsupported or empty DynamoDB AttributeValue in stream record");
    }

    private static String firstNonBlank(String... candidates) {
        if (candidates == null) {
            return null;
        }
        for (String candidate : candidates) {
            if (candidate != null && !candidate.trim().isEmpty()) {
                return candidate.trim();
            }
        }
        return null;
    }
}

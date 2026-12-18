package com.blanketrun.model;

import software.amazon.awssdk.enhanced.dynamodb.AttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.AttributeValueType;
import software.amazon.awssdk.enhanced.dynamodb.EnhancedType;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Explicitly maps {@link ClaimStatus} to and from DynamoDB String ({@code S}) attributes.
 */
public class ClaimStatusConverter implements AttributeConverter<ClaimStatus> {

    @Override
    public AttributeValue transformFrom(ClaimStatus input) {
        if (input == null) {
            throw new IllegalArgumentException("ClaimStatus must not be null");
        }
        return AttributeValue.fromS(input.name());
    }

    @Override
    public ClaimStatus transformTo(AttributeValue input) {
        if (input == null || Boolean.TRUE.equals(input.nul()) || input.s() == null) {
            throw new IllegalArgumentException("ClaimStatus AttributeValue must be a non-null string");
        }
        return ClaimStatus.valueOf(input.s());
    }

    @Override
    public EnhancedType<ClaimStatus> type() {
        return EnhancedType.of(ClaimStatus.class);
    }

    @Override
    public AttributeValueType attributeValueType() {
        return AttributeValueType.S;
    }
}

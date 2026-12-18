package com.blanketrun.model;

import software.amazon.awssdk.enhanced.dynamodb.AttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.AttributeValueType;
import software.amazon.awssdk.enhanced.dynamodb.EnhancedType;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Maps optional {@link ClaimStatus} fields (such as {@code previousStatus}) to and from
 * DynamoDB String ({@code S}) attributes while allowing {@code null}.
 */
public class NullableClaimStatusConverter implements AttributeConverter<ClaimStatus> {

    @Override
    public AttributeValue transformFrom(ClaimStatus input) {
        if (input == null) {
            return AttributeValue.fromNul(true);
        }
        return AttributeValue.fromS(input.name());
    }

    @Override
    public ClaimStatus transformTo(AttributeValue input) {
        if (input == null || Boolean.TRUE.equals(input.nul()) || input.s() == null) {
            return null;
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

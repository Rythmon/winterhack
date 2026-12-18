package com.blanketrun.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Binds {@code aws.*} properties from {@code application.properties}.
 */
@ConfigurationProperties(prefix = "aws")
public class DynamoDbProperties {

    private String region = "ap-southeast-2";
    private String profile = "";
    private DynamoDb dynamodb = new DynamoDb();

    public String getRegion() {
        return region;
    }

    public void setRegion(String region) {
        this.region = region;
    }

    public String getProfile() {
        return profile;
    }

    public void setProfile(String profile) {
        this.profile = profile;
    }

    public DynamoDb getDynamodb() {
        return dynamodb;
    }

    public void setDynamodb(DynamoDb dynamodb) {
        this.dynamodb = dynamodb;
    }

    public static class DynamoDb {

        private long claimExpirySeconds = 1800L;
        private Expiry expiry = new Expiry();
        private Tables tables = new Tables();

        public long getClaimExpirySeconds() {
            return claimExpirySeconds;
        }

        public void setClaimExpirySeconds(long claimExpirySeconds) {
            this.claimExpirySeconds = claimExpirySeconds;
        }

        public Expiry getExpiry() {
            return expiry;
        }

        public void setExpiry(Expiry expiry) {
            this.expiry = expiry;
        }

        public Tables getTables() {
            return tables;
        }

        public void setTables(Tables tables) {
            this.tables = tables;
        }
    }

    public static class Expiry {

        private long fixedDelayMs = 60000L;
        private int pageSize = 25;
        private int maxPagesPerShard = 10;

        public long getFixedDelayMs() {
            return fixedDelayMs;
        }

        public void setFixedDelayMs(long fixedDelayMs) {
            this.fixedDelayMs = fixedDelayMs;
        }

        public int getPageSize() {
            return pageSize;
        }

        public void setPageSize(int pageSize) {
            this.pageSize = pageSize;
        }

        public int getMaxPagesPerShard() {
            return maxPagesPerShard;
        }

        public void setMaxPagesPerShard(int maxPagesPerShard) {
            this.maxPagesPerShard = maxPagesPerShard;
        }
    }

    public static class Tables {

        private String collectionPoints = "BlanketRun_CollectionPoints";
        private String stock = "BlanketRun_Stock";
        private String shelters = "BlanketRun_Shelters";
        private String shelterRequests = "BlanketRun_ShelterRequests";
        private String claims = "BlanketRun_Claims";
        private String stockLedger = "BlanketRun_StockLedger";

        public String getCollectionPoints() {
            return collectionPoints;
        }

        public void setCollectionPoints(String collectionPoints) {
            this.collectionPoints = collectionPoints;
        }

        public String getStock() {
            return stock;
        }

        public void setStock(String stock) {
            this.stock = stock;
        }

        public String getShelters() {
            return shelters;
        }

        public void setShelters(String shelters) {
            this.shelters = shelters;
        }

        public String getShelterRequests() {
            return shelterRequests;
        }

        public void setShelterRequests(String shelterRequests) {
            this.shelterRequests = shelterRequests;
        }

        public String getClaims() {
            return claims;
        }

        public void setClaims(String claims) {
            this.claims = claims;
        }

        public String getStockLedger() {
            return stockLedger;
        }

        public void setStockLedger(String stockLedger) {
            this.stockLedger = stockLedger;
        }
    }
}

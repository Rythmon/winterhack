package com.blanketrun.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class TableNames {

    private final String collectionPoints;
    private final String stock;
    private final String shelters;
    private final String shelterRequests;
    private final String claims;
    private final String stockLedger;
    private final String idempotency;
    private final String donations;
    private final String donationRequests;
    private final String communityRequests;
    private final String communityRuns;
    private final String routeCache;

    public TableNames(
            @Value("${dynamodb.table.collection-points:BlanketRun_CollectionPoints}") String collectionPoints,
            @Value("${dynamodb.table.stock:BlanketRun_Stock}") String stock,
            @Value("${dynamodb.table.shelters:BlanketRun_Shelters}") String shelters,
            @Value("${dynamodb.table.shelter-requests:BlanketRun_ShelterRequests}") String shelterRequests,
            @Value("${dynamodb.table.claims:BlanketRun_Claims}") String claims,
            @Value("${dynamodb.table.stock-ledger:BlanketRun_StockLedger}") String stockLedger,
            @Value("${dynamodb.table.idempotency:BlanketRun_Idempotency}") String idempotency,
            @Value("${dynamodb.table.donations:BlanketRun_Donations}") String donations,
            @Value("${dynamodb.table.donation-requests:BlanketRun_DonationRequests}") String donationRequests,
            @Value("${dynamodb.table.community-requests:BlanketRun_CommunityRequests}") String communityRequests,
            @Value("${dynamodb.table.community-runs:BlanketRun_CommunityRuns}") String communityRuns,
            @Value("${dynamodb.table.route-cache:BlanketRun_RouteCache}") String routeCache
    ) {
        this.collectionPoints = collectionPoints;
        this.stock = stock;
        this.shelters = shelters;
        this.shelterRequests = shelterRequests;
        this.claims = claims;
        this.stockLedger = stockLedger;
        this.idempotency = idempotency;
        this.donations = donations;
        this.donationRequests = donationRequests;
        this.communityRequests = communityRequests;
        this.communityRuns = communityRuns;
        this.routeCache = routeCache;
    }

    public String collectionPoints() { return collectionPoints; }
    public String stock()            { return stock; }
    public String shelters()         { return shelters; }
    public String shelterRequests()  { return shelterRequests; }
    public String claims()           { return claims; }
    public String stockLedger()      { return stockLedger; }
    public String idempotency()      { return idempotency; }
    public String donations()        { return donations; }
    public String donationRequests() { return donationRequests; }
    public String communityRequests(){ return communityRequests; }
    public String communityRuns()    { return communityRuns; }
    public String routeCache()       { return routeCache; }
}

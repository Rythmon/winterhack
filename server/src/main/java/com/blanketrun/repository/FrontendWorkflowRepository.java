package com.blanketrun.repository;

import com.blanketrun.config.TableNames;
import com.blanketrun.model.*;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.*;
import java.util.*;

@Repository
public class FrontendWorkflowRepository {
 private final DynamoDbTable<DonationRequestRecord> donationRequests; private final DynamoDbTable<CommunityRequestRecord> communityRequests; private final DynamoDbTable<CommunityRunRecord> communityRuns;
 public FrontendWorkflowRepository(DynamoDbEnhancedClient client, TableNames names){
  donationRequests=client.table(names.donationRequests(),TableSchema.fromBean(DonationRequestRecord.class)); communityRequests=client.table(names.communityRequests(),TableSchema.fromBean(CommunityRequestRecord.class)); communityRuns=client.table(names.communityRuns(),TableSchema.fromBean(CommunityRunRecord.class));
 }
 public DonationRequestRecord getDonation(String id){return donationRequests.getItem(Key.builder().partitionValue(id).build());}
 public void put(DonationRequestRecord r){donationRequests.putItem(r);} public List<DonationRequestRecord> donations(){return donationRequests.scan().items().stream().toList();}
 public CommunityRequestRecord getCommunity(String id){return communityRequests.getItem(Key.builder().partitionValue(id).build());}
 public void put(CommunityRequestRecord r){communityRequests.putItem(r);} public List<CommunityRequestRecord> communities(){return communityRequests.scan().items().stream().toList();}
 public CommunityRunRecord getRun(String id){return communityRuns.getItem(Key.builder().partitionValue(id).build());}
 public void put(CommunityRunRecord r){communityRuns.putItem(r);} public List<CommunityRunRecord> runs(){return communityRuns.scan().items().stream().toList();}
}

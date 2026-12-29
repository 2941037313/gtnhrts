package com.gtnhrts.building.topdown.server.service.page;
import com.gtnhrts.building.topdown.network.storage.S2CRtsStoragePagePayload;
public final class PageResult {
 private final S2CRtsStoragePagePayload payload; private final int safePage;
 public PageResult(S2CRtsStoragePagePayload payload,int safePage){this.payload=payload;this.safePage=safePage;}
 public S2CRtsStoragePagePayload payload(){return payload;} public int safePage(){return safePage;}
}

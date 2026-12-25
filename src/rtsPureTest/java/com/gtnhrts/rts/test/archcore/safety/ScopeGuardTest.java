package com.gtnhrts.rts.test.archcore.safety;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionSource;
import com.gtnhrts.rts.archcore.safety.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ScopeGuardTest {
    static ScopeRequest request(){return new ScopeRequest(ProtectionPolicyTest.ACTOR,com.gtnhrts.rts.api.core.CommandOrigin.PLAYER_UI,ProtectionPolicyTest.SCOPE,0,7L,SafetyAction.PLACE,ProtectionPolicyTest.P);}
    @Test void scopeAllowDenyUnknownAre032Never017Or018AndPassUpstreamCode(){
        ScopeGuard allow=new ScopeGuard(r->ScopeVerdict.allow(),ProtectionPolicyTest.perms(true));
        assertEquals(ProtectionDecision.ALLOW,allow.check(request()).decision());
        ScopeGuard deny=new ScopeGuard(r->ScopeVerdict.deny("RTS-POL-003","rts.pol.outside","outside workspace"),ProtectionPolicyTest.perms(true));
        SafetyVerdict d=deny.check(request()); assertEquals(ProtectionDecision.DENY,d.decision()); assertEquals("RTS-BLD-032",d.code()); assertTrue(d.detail().contains("RTS-POL-003")); assertTrue(d.conflicts().contains("RTS-POL-003"));
        ScopeGuard unknown=new ScopeGuard(r->ScopeVerdict.unknown("RTS-POL-009","rts.pol.unknown","allowlist unreadable"),ProtectionPolicyTest.perms(true));
        SafetyVerdict u=unknown.check(request()); assertEquals(ProtectionDecision.UNKNOWN,u.decision()); assertEquals("RTS-BLD-032",u.code()); assertTrue(u.detail().contains("RTS-POL-009"));
        assertFalse(u.code().equals("RTS-BLD-017")||u.code().equals("RTS-BLD-018"));
        assertEquals(ProtectionDecision.UNKNOWN,new ScopeGuard(r->null,ProtectionPolicyTest.perms(true)).check(request()).decision());
        assertEquals(ProtectionDecision.UNKNOWN,new ScopeGuard(r->{throw new IllegalStateException("scope unavailable");},ProtectionPolicyTest.perms(true)).check(request()).decision());
    }
    @Test void permissionIsCheckedFirstAndDeniedScopePortIsNeverCalled(){
        AtomicInteger portCalls=new AtomicInteger();
        ScopeGuard g=new ScopeGuard(r->{portCalls.incrementAndGet();return ScopeVerdict.allow();},ProtectionPolicyTest.perms(false));
        SafetyVerdict v=g.check(request()); assertEquals(ProtectionDecision.DENY,v.decision()); assertEquals("RTS-CORE-015",v.code());
        assertTrue(v.messageKey().startsWith("rts.")); assertTrue(v.conflicts().contains("RTS-PERM-001")); assertEquals(0,portCalls.get());
    }
    @Test void scopeIsIndependentAutomationScopeNotProtection(){
        ScopeGuard allowed=new ScopeGuard(r->ScopeVerdict.allow(),ProtectionPolicyTest.perms(true));
        assertEquals(ProtectionDecision.ALLOW,allowed.check(request()).decision());
        SafetyPolicy protection=ProtectionPolicyTest.policy(java.util.List.of(ProtectionPolicyTest.provider(ProtectionDecision.DENY,com.gtnhrts.rts.api.build.ProtectionSource.PASSIVE,"existing")),ProtectionPolicyTest.idleWip(),null);
        SafetyVerdict protectedVerdict=protection.evaluate(ProtectionPolicyTest.req(SafetyAction.PLACE));
        assertEquals(ProtectionDecision.DENY,protectedVerdict.decision()); assertEquals(ProtectionSource.PASSIVE,protectedVerdict.source()); assertEquals("RTS-BLD-017",protectedVerdict.code());
    }
    private static String codeOf(SafetyVerdict v){return v.code();}
}

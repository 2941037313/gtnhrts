package com.gtnhrts.rts.addons.ai.ui;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.ext.ai.*;
import com.gtnhrts.rts.core.diag.Redactor;
import java.util.*;
import org.junit.jupiter.api.Test;

final class AiViewModelTest {
    private static final String H = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    static final class Bridge implements AiPageUiPort {
        AiPageState state; ApprovalBinding current; final List<com.gtnhrts.rts.api.ui.UiCommand> sent = new ArrayList<>(); int reads;
        public AiPageState read(long now) { reads++; return state; } public Optional<ApprovalBinding> currentBinding(String id) { return Optional.ofNullable(current); }
        public boolean submit(com.gtnhrts.rts.api.ui.UiCommand c) { sent.add(c); return true; }
    }
    private static AiPageState state(boolean enabled, boolean configured) { return new AiPageState(enabled,configured,List.of(),List.of(),List.of(),""); }
    private static ApprovalBinding binding(String argsHash) { return new ApprovalBinding("ap-1","req-1","ai.write","target",2,"world",H,argsHash,"player","session",1000L); }
    @Test void toolCardMasksSensitiveArgsAndNeverTreatsPendingOrUncertainAsSuccess() {
        Map<String,String> args = new LinkedHashMap<>(); args.put("api_key","synthetic-api-key"); args.put("detail","synthetic-sensitive-detail"); args.put("safe_count","2");
        ToolCallRequest req = new ToolCallRequest("req-1","call-1","ai.write","https://private.example/path",2,"scope",args,Map.of("server","private.example"),"p","s");
        Redactor redactor = new Redactor();
        AiToolCardView card = AiToolCardView.from(req,ToolRisk.MUTATING,ToolRequestState.PENDING,"synthetic OK no error","RTS-AI-032",redactor);
        assertFalse(card.terminalSuccess()); assertEquals(ToolRequestState.PENDING,card.state()); assertFalse(card.mayDisplayApprovalButton());
        String all = card.toString(); assertFalse(all.contains("synthetic-api-key")); assertFalse(all.contains("synthetic-sensitive-detail")); assertTrue(all.contains("***")); assertEquals(12,card.argsHashShort().length()); assertEquals(12,card.planHashShort().length()); assertEquals("RTS-AI-032",card.errorCode());
        assertEquals(8,Arrays.stream(ToolRequestState.values()).map(AiToolCardView::stateLabelKey).distinct().count());
        assertTrue(AiToolCardView.from(req,ToolRisk.READ_ONLY,ToolRequestState.SUCCEEDED,"ok","bad upstream body",redactor).errorCode().isEmpty());
        assertTrue(AiToolCardView.from(req,ToolRisk.MUTATING,ToolRequestState.SUCCEEDED,"https://private.example/leak","",redactor).resultSummary().equals("***"));
    }
    @Test void approvalRequiresHumanCurrentBindingUnexpiredAndNoModelButton() {
        AiApprovalView view = new AiApprovalView(binding(H),"WAITING_APPROVAL");
        assertTrue(view.canDecide(true,999L)); assertFalse(view.canDecide(false,999L)); assertFalse(view.canDecide(true,1000L));
        assertTrue(view.bindingMatches(binding(H))); assertFalse(view.bindingMatches(binding("f".repeat(64))));
        assertFalse(AiPage.allowsApprovalControl(true,null)); assertFalse(AiPage.allowsApprovalControl(true,new AiToolCardView("r","ai.write",ToolRisk.MUTATING,ToolRequestState.PENDING,"t","a","p","","")));
        Bridge p = new Bridge(); p.state=state(true,true); p.current=binding(H); AiPage page=new AiPage(p);
        assertTrue(page.decideApproval(view,ApprovalDecision.APPROVED,true,100L)); var cmd=p.sent.get(0); assertEquals("ai.approval.decide",cmd.type()); assertEquals("APPROVED",cmd.args().get("decision")); assertEquals(H,cmd.args().get("planHash")); assertEquals(H,cmd.args().get("argsHash"));
        int before=p.sent.size(); assertFalse(page.decideApproval(view,ApprovalDecision.APPROVED,false,100L)); assertEquals(before,p.sent.size());
        p.current=binding("e".repeat(64)); assertFalse(page.decideApproval(view,ApprovalDecision.APPROVED,true,100L)); assertEquals(before,p.sent.size());
        p.current=binding(H); assertFalse(page.decideApproval(view,ApprovalDecision.DENIED,true,1000L)); assertEquals(before,p.sent.size());
    }
    @Test void defaultOffNotConfiguredAndComposingEnterCannotSendOrCancel() {
        Bridge p = new Bridge(); p.state=state(false,false); AiPage page=new AiPage(p);
        assertFalse(page.available(1L)); assertEquals("rts.ai.ui.disabledGoSettings",page.state(1L).disabledKey()); assertFalse(page.sendChat("hello",false,1L)); assertFalse(page.sendChat("hello",true,1L)); assertFalse(page.stop(1L)); assertFalse(page.cancel("req-1",1L)); assertTrue(p.sent.isEmpty());
        p.state=state(true,false); assertEquals("rts.ai.ui.notConfigured",page.state(1L).disabledKey()); assertFalse(page.sendChat("hello",false,1L));
        p.state=state(true,true); assertFalse(page.sendChat("   ",false,1L)); assertFalse(page.sendChat("hello",true,1L)); assertTrue(page.sendChat("synthetic user text",false,1L)); var sent=p.sent.get(0); assertEquals("ai.chat.send",sent.type()); assertEquals("PLAYER_UI",sent.origin().name()); assertEquals("synthetic user text",sent.args().get("message"));
        assertTrue(page.cancel("req-1",1L)); assertEquals("ai.cancel",p.sent.get(1).type()); assertTrue(page.stop(1L)); assertEquals("ai.stop",p.sent.get(2).type()); assertEquals(3,page.submittedIntents());
    }
    @Test void cancelAndUncertainStatesShowTrueStatusAndNoOptimisticCompletion() {
        AiCancelView stopped=AiCancelView.from("r1",ToolRequestState.CANCELLED,true); assertTrue(stopped.cancelled()); assertFalse(stopped.executing()); assertEquals("rts.ai.ui.cancel.stoppedUnsent",stopped.statusKey());
        AiCancelView sent=AiCancelView.from("r2",ToolRequestState.UNCERTAIN,false); assertFalse(sent.cancelled()); assertTrue(sent.executing()); assertEquals("rts.ai.ui.cancel.sentReconcile",sent.statusKey());
        AiMessageView m=new AiMessageView("m1","assistant","STREAMING","ab",true,List.of()); assertTrue(m.partial()); assertEquals("abcd",m.appendPartial("cd").content()); AiMessageView cancelled=m.finish(true); assertFalse(cancelled.partial()); assertEquals("CANCELLED",cancelled.state());
        AiConversationView cv=new AiConversationView(2); for(int i=0;i<5;i++) cv.append(new AiMessageView("m"+i,"user","COMPLETED","x",false,List.of()));
        assertEquals(3,cv.pageCount()); assertEquals(List.of("m4"),cv.visible().stream().map(AiMessageView::id).toList()); assertTrue(cv.setPage(0)); assertEquals(List.of("m0","m1"),cv.visible().stream().map(AiMessageView::id).toList());
        cv.append(new AiMessageView("stream","assistant","STREAMING","A",true,List.of())); cv.appendChunk("stream","B"); assertEquals("AB",cv.all().get(5).content()); assertTrue(cv.appendChunk("stream","C")); assertTrue(cv.finish("stream",false)); assertFalse(cv.appendChunk("stream","late")); assertEquals("ABC",cv.all().get(5).content());
        assertEquals("bbb",cv.longTextPage("aaabbbccc",3,1));
    }
}

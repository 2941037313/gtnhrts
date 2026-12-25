package com.gtnhrts.rts.test.archcore.blueprint;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import com.gtnhrts.rts.archcore.blueprint.transform.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class StateTransformTest {
    static final GridPos ZERO=new GridPos(0,0,0);
    static BlueprintCell cell(Map<String,String> props,Map<String,String> config,Map<String,String> be){
        return new BlueprintCell(ZERO,"gt:test",7,props,config,be,List.of(StructureRole.CASING));
    }
    @Test void geometryKeysTransformAndNonGeometryAndMetaRolesArePreserved() {
        Transform t=new Transform(Face.WEST,Face.UP,0);
        Map<String,String> props=new LinkedHashMap<>();
        for(String k:List.of("facing","frontfacing","upwards_facing","cover_face","ae_facing","output_face"))props.put(k,"north");
        props.put("cover_faces","south,north,up"); props.put("connections","east,west"); props.put("conn_NORTH","true");
        props.put("axis","x"); props.put("half","UP"); props.put("tier","EV"); props.put("signal","{\"int\":3}");
        Map<String,String> config=new LinkedHashMap<>(); config.put("machineId","gt:test"); config.put("facing","north"); config.put("cover_faces","north,south");
        Map<String,String> be=new LinkedHashMap<>(); be.put("tier","{\"int\":2}"); be.put("facing",BeFieldCodec.encode(BeFieldCodec.stringValue("north")));
        StateTransform.Result r=StateTransform.transform(cell(props,config,be),t);
        assertTrue(r.valid(),r.issues().toString()); BlueprintCell out=r.cell();
        Face expected=TransformMath.faceAfter(t,Face.NORTH);
        for(String k:List.of("facing","frontfacing","upwards_facing","cover_face","ae_facing","output_face")) assertEquals(expected.name(),out.props().get(k),k);
        TreeSet<Face> faces=new TreeSet<>(); for(Face f:new Face[]{Face.SOUTH,Face.NORTH,Face.UP}) faces.add(TransformMath.faceAfter(t,f));
        StringBuilder expectedSet=new StringBuilder(); for(Face f:faces){if(expectedSet.length()>0)expectedSet.append(',');expectedSet.append(f.name());}
        assertEquals(expectedSet.toString(),out.props().get("cover_faces")); assertEquals("NORTH,SOUTH",out.props().get("connections"));
        assertTrue(out.props().containsKey("conn_"+TransformMath.faceAfter(t,Face.NORTH).name())); assertFalse(out.props().containsKey("conn_NORTH"));
        assertEquals("true",out.props().get("conn_"+TransformMath.faceAfter(t,Face.NORTH).name()));
        assertEquals("z",out.props().get("axis")); assertEquals("UP",out.props().get("half"));
        assertEquals("EV",out.props().get("tier")); assertEquals("{\"int\":3}",out.props().get("signal"));
        assertEquals("gt:test",out.config().get("machineId")); assertEquals(expected.name(),out.config().get("facing"));
        assertTrue(out.config().containsKey("cover_faces") && out.config().get("cover_faces").contains(TransformMath.faceAfter(t,Face.SOUTH).name()));
        assertEquals("{\"int\":2}",out.beFields().get("tier")); assertEquals(BeFieldCodec.encode(BeFieldCodec.stringValue(expected.name())),out.beFields().get("facing"));
        assertEquals(7,out.meta()); assertEquals(List.of(StructureRole.CASING),out.roles()); assertEquals(ZERO,out.local());
    }
    @Test void unknownPropsBadGeometryAndHorizontalHalfAreBlockers002WithoutChangingMeta() {
        Transform identity=TransformMath.identity();
        StateTransform.Result unknown=StateTransform.transform(cell(Map.of("mystery","x"),Map.of(),Map.of()),identity);
        assertFalse(unknown.valid()); assertTrue(unknown.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-002") && i.severity()==Severity.BLOCKER));
        StateTransform.Result badFace=StateTransform.transform(cell(Map.of("facing","sideways"),Map.of(),Map.of()),identity); assertFalse(badFace.valid()); assertTrue(badFace.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-002")));
        Transform tipped=new Transform(Face.EAST,Face.NORTH,0);
        StateTransform.Result half=StateTransform.transform(cell(Map.of("half","UP"),Map.of(),Map.of()),tipped);
        assertFalse(half.valid()); assertTrue(half.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-002") && i.detail().contains("half")));
        assertEquals(7,half.cell().meta());
        StateTransform.Result badAxis=StateTransform.transform(cell(Map.of("axis","q"),Map.of(),Map.of()),identity); assertFalse(badAxis.valid());
        StateTransform.Result conn=StateTransform.transform(cell(Map.of("conn_NORTH","maybe"),Map.of(),Map.of()),identity); assertFalse(conn.valid());
        StateTransform.Result badT=StateTransform.transform(cell(Map.of(),Map.of(),Map.of()),new Transform(Face.UP,Face.UP,0)); assertFalse(badT.valid()); assertTrue(badT.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-002")));
        assertTrue(StateTransform.transform(cell(Map.of(),Map.of(),Map.of()),identity).valid());
        assertEquals("TRUE".toLowerCase(),"true");
    }
}

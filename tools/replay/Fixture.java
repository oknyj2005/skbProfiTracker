import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.*;
import java.nio.file.*;
public class Fixture {
    public static void main(String[] args)throws Exception {
        var cf = ClassFile.of();
        var gui=ClassDesc.of("com.skbprofitracker.utils.GuiUtils");
        for(String type : new String[]{"events/publishers/InventoryItemPickupPublisher","events/publishers/SacksItemPickupPublisher","events/publishers/SlayerDropPublisher","tracker/BucketLedger","events/publishers/PickupSettlement$Session"}){
            String name="com/skbprofitracker/"+type+".class";
            var m=cf.parse(Path.of(args[0],name));
            var bytes=cf.transformClass(m,ClassTransform.transformingMethods((mb,e)->{
                if(!(e instanceof CodeModel cm)) {mb.with(e);return;}
                String fn=cm.parent().orElseThrow().methodName().stringValue();
                switch(fn){
                  case "collectInventory","collectContainer" -> mb.withCode(c->c.getstatic(gui,fn.equals("collectInventory")?"inventory":"container",ClassDesc.of("java.util.Map")).areturn());
                  case "isConversionScreen" -> mb.withCode(c->c.iconst_0().ireturn());
                  default -> mb.transformCode(cm,(cb,inst)->{
                    if(inst instanceof InvokeInstruction i && i.name().equalsString("currentTimeMillis") && i.owner().asInternalName().equals("java/lang/System"))
                        cb.invokestatic(gui,fn.equals("addPendingRemoval")?"removalTime":"now",MethodTypeDesc.of(ConstantDescs.CD_long));
                    else cb.with(inst);
                  });
                }
            }));
            var out=Path.of("mock",name);
            Files.createDirectories(out.getParent());
            Files.write(out,bytes);
        }
    }
}


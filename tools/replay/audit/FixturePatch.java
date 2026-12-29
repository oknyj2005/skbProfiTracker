import java.lang.classfile.*;
import java.nio.file.*;
public class FixturePatch {
 public static void main(String[] args)throws Exception{
  var cf=ClassFile.of();
  for(String type: new String[]{"events/publishers/InventoryItemPickupPublisher","tracker/ActivityBucket"}){
    String name="com/skbprofitracker/"+type+".class";
    var model=cf.parse(Path.of(type.startsWith("events")?args[0]:args[1],name));
    var out=cf.transformClass(model,ClassTransform.transformingMethods((b,e)->{
     if(!(e instanceof CodeModel code)){b.with(e);return;}
     switch(code.parent().orElseThrow().methodName().stringValue()){
      case "onBeforeContainerClick" -> b.withCode(c->c.iload(1).iload(2).invokestatic(
          java.lang.constant.ClassDesc.of("InputHooks"), "record",
          java.lang.constant.MethodTypeDesc.ofDescriptor("(II)V")).return_());
      case "onHandSackUse", "checkTeleport" -> b.withCode(c->c.return_());
      case "isFishing" -> b.withCode(c->c.iconst_0().ireturn());
      case "inventoryFingerprint" -> b.withCode(c->c.ldc("stable").areturn());
      default -> b.with(e);
     }
    }));
    Path file=Path.of(name);
    Files.createDirectories(file.getParent());Files.write(file,out);
  }
 }
}

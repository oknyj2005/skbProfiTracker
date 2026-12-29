import java.lang.classfile.*;
import java.lang.constant.*;
import java.nio.file.*;
public class OfflineScope {
 public static void main(String[]args)throws Exception{
  String name="com/skbprofitracker/environment/TrackingEnvironment.class";
  var cf=ClassFile.of();var model=cf.parse(Path.of(args[0],name));
  var modified=cf.transformClass(model,ClassTransform.transformingMethods((b,e)->{
    if(e instanceof CodeModel code && code.parent().orElseThrow().methodName().stringValue().startsWith("refresh$")){
     b.withCode(c->c.aload(0).invokevirtual(model.thisClass().asSymbol(),"getCaptureScope",MethodTypeDesc.of(ClassDesc.of("com.skbprofitracker.environment.TrackingScope"))).areturn());
    } else b.with(e);
  }));
  var path=Path.of(name);Files.createDirectories(path.getParent());Files.write(path,modified);
 }
}

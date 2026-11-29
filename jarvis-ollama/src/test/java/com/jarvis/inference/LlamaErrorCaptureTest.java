package com.jarvis.inference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
class LlamaErrorCaptureTest {
 @TempDir Path root;
 @Test void disabledCaptureDoesNotPersistRequest(){assertThat(LlamaErrorCapture.save("",new ObjectMapper(),Map.of("private","request"),Map.of(),Map.of())).isEmpty();}
 @Test void optInBundleIsPrivateAndExactOnPosix()throws Exception{
  Assumptions.assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"));
  var request=Map.<String,Object>of("messages",List.of(Map.of("role","user","content","private request")),"max_tokens",1240);var mapper=new ObjectMapper();
  Path capture=LlamaErrorCapture.save(root.resolve("capture").toString(),mapper,request,Map.of("requestId","r"),Map.of("code",500)).orElseThrow();
  assertThat(Files.getPosixFilePermissions(capture)).isEqualTo(PosixFilePermissions.fromString("rw-------"));assertThat(Files.getPosixFilePermissions(capture.getParent())).isEqualTo(PosixFilePermissions.fromString("rwx------"));assertThat(mapper.readTree(Files.readString(capture)).get("request")).isEqualTo(mapper.valueToTree(request));
 }
}

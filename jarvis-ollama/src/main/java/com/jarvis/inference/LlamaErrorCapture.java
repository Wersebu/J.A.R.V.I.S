package com.jarvis.inference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
/** Opt-in, owner-only replay bundle for the operator. Never enabled implicitly. */
final class LlamaErrorCapture {
 private LlamaErrorCapture(){}
 static Optional<Path> save(String directory,ObjectMapper mapper,Map<String,Object> request,Map<String,Object> correlation,Map<String,Object> error){
  if(directory==null||directory.isBlank())return Optional.empty();
  try{
   Path root=Path.of(directory).toAbsolutePath().normalize();
   if(Files.isSymbolicLink(root))throw new java.io.IOException("Capture directory is a symlink");
   Files.createDirectories(root,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
   if(!Files.getPosixFilePermissions(root).equals(PosixFilePermissions.fromString("rwx------")))throw new java.io.IOException("Capture directory must be private");
   byte[] bytes=mapper.writeValueAsBytes(Map.of("request",request,"correlation",correlation,"safeError",error));
   if(bytes.length>16*1024*1024)throw new java.io.IOException("Capture exceeds limit");
   Path file=Files.createFile(root.resolve("llama-error-"+UUID.randomUUID()+".json"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
   try{Files.write(file,bytes,StandardOpenOption.WRITE);return Optional.of(file);}catch(Exception failure){Files.deleteIfExists(file);throw failure;}
  }catch(Exception failure){org.slf4j.LoggerFactory.getLogger(LlamaErrorCapture.class).warn("LLAMA_ERROR_CAPTURE_UNAVAILABLE reason={}",failure.getClass().getSimpleName());return Optional.empty();}
 }
}

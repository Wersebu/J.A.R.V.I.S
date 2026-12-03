package com.jarvis.core.service;

import com.jarvis.common.ai.*;
import com.jarvis.core.google.SecretCipher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;

@Service
public class InferenceCredentialStorage implements InferenceCredentialStore {
    private final SecretCipher cipher;
    private final Path file;
    private final String environmentKey;
    public InferenceCredentialStorage(SecretCipher cipher,
            @Value("${jarvis.inference.openai.key-file:data/openai-api-key.enc}") String path,
            @Value("${OPENAI_API_KEY:}") String environmentKey) {
        this.cipher=cipher;this.file=Path.of(path);this.environmentKey=environmentKey;
    }
    public synchronized String openAiKey() {
        try { return Files.exists(file)?cipher.decrypt(Files.readString(file),"inference|openai"):environmentKey; }
        catch(Exception e){throw new AIProviderException("OPENAI_CREDENTIAL_READ_FAILED");}
    }
    public synchronized void saveOpenAiKey(String key) {
        Path temporary=null;
        try {
            Path target=file.toAbsolutePath();Files.createDirectories(target.getParent());
            temporary=Files.createTempFile(target.getParent(),"openai-",".enc");
            if(Files.getFileStore(temporary).supportsFileAttributeView("posix"))
                Files.setPosixFilePermissions(temporary,PosixFilePermissions.fromString("rw-------"));
            Files.writeString(temporary,cipher.encrypt(key,"inference|openai"));
            Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }catch(Exception e){throw new AIProviderException("OPENAI_CREDENTIAL_SAVE_FAILED");}
        finally{if(temporary!=null)try{Files.deleteIfExists(temporary);}catch(Exception ignored){}}
    }
}

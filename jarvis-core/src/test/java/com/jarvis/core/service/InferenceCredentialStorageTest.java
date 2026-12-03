package com.jarvis.core.service;
import com.jarvis.core.google.SecretCipher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.assertj.core.api.Assertions.*;
class InferenceCredentialStorageTest {
    @TempDir Path temp;
    @Test void keyIsEncryptedAndSurvivesAStoreRestart()throws Exception{
        var path=temp.resolve("key.enc");var cipher=new SecretCipher(new byte[32]);
        var store=new InferenceCredentialStorage(cipher,path.toString(),"env-key");
        assertThat(store.openAiKey()).isEqualTo("env-key");store.saveOpenAiKey("sk-private-test-key");
        assertThat(Files.readString(path)).doesNotContain("sk-private-test-key");
        assertThat(new InferenceCredentialStorage(cipher,path.toString(),"").openAiKey()).isEqualTo("sk-private-test-key");
    }
}

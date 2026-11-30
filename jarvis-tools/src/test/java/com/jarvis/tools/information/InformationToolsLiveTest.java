package com.jarvis.tools.information;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.tools.ToolRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;

/** Explicit public test location, never an inference about the user's location. */
@EnabledIfSystemProperty(named="jarvis.live.information",matches="true")
class InformationToolsLiveTest {
    @Test @Timeout(45) void actualWeatherAndExchangeSourcesReturnDatedEvidence()throws Exception{
        var report=new LinkedHashMap<String,Object>();report.put("testLocation","Krakow, Poland (explicit fixture)");report.put("passed",false);
        try{
            var http=new InformationHttpClient();
            var weather=new WeatherTool(http).execute(new ToolRequest("weather","GET","live-check","weather","","",Map.of("location","Krakow","mode","daily","date","tomorrow","days",1)));
            report.put("weather",weather);
            assertThat(weather.success()).as("Actual Open-Meteo forecast: %s",weather.errorMessage()).isTrue();
            assertThat(weather.data().get("requestedDate")).isEqualTo(LocalDate.now(ZoneId.of("Europe/Warsaw")).plusDays(1).toString());
            var exchange=new ExchangeRateTool(http).execute(new ToolRequest("exchange","RATE","live-check","exchange","","",Map.of("currency","USD")));
            report.put("exchange",exchange);assertThat(exchange.success()).as("Actual NBP source: %s",exchange.errorMessage()).isTrue();
            report.put("passed",true);
        }finally{
            var directory=Path.of(System.getProperty("jarvis.test.report-directory","target/acceptance-reports"));Files.createDirectories(directory);
            Files.writeString(directory.resolve("information-live.json"),new ObjectMapper().findAndRegisterModules().writerWithDefaultPrettyPrinter().writeValueAsString(report));
        }
    }
}

package com.jarvis.tools.planner;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;
class AdaptivePlanTest {
 @TempDir Path directory;
 @Test void longPlanAndGoalSurviveReloadAndExpansion(){
  String goal="goal ".repeat(200);
  var service=new TaskPlanService(new ObjectMapper(),directory.toString());
  var titles=IntStream.range(0,150).mapToObj(i->"Step "+i).toList();
  service.create("conversation",goal,titles);
  service.addSteps("conversation",titles);
  var restored=new TaskPlanService(new ObjectMapper(),directory.toString()).find("conversation").orElseThrow();
  assertEquals(300,restored.steps().size());
  assertEquals(goal.strip(),restored.goal());
 }
}

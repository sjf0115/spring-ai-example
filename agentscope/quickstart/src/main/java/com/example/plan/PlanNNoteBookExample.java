package com.example.plan;

import io.agentscope.core.ReActAgent;
import io.agentscope.core.hook.Hook;
import io.agentscope.core.hook.HookEvent;
import io.agentscope.core.hook.PostActingEvent;
import io.agentscope.core.memory.InMemoryMemory;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.DashScopeChatModel;
import io.agentscope.core.model.EndpointType;
import io.agentscope.core.plan.PlanNotebook;
import io.agentscope.core.plan.model.Plan;
import io.agentscope.core.plan.model.SubTask;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import io.agentscope.core.tool.Toolkit;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.example.bean.Constant.MODEL_NAME;

/**
 * 功能：PlanNNoteBook 示例
 * 作者：@SmartSi
 * 博客：https://smartsi.blog.csdn.net/
 * 公众号：大数据生态
 * 日期：2026/5/8 22:55
 */
public class PlanNNoteBookExample {

    // 工具
    public static class PlanTools {
        private static final Map<String, String> fileStorage = new HashMap<>();

        @Tool(name = "write_file", description = "Write content to a file")
        public Mono<String> writeFile(
                @ToolParam(name = "filename", description = "File name") String filename,
                @ToolParam(name = "content", description = "Content") String content) {
            System.out.println("[Tool] write file " + filename + " (" + content.length() + " chars)");
            fileStorage.put(filename, content);
            return Mono.just("File saved: " + filename);
        }

        @Tool(name = "read_file", description = "Read content from a file")
        public Mono<String> readFile(@ToolParam(name = "filename", description = "File name") String filename) {
            System.out.println("[Tool] read file " + filename);
            if (!fileStorage.containsKey(filename)) {
                return Mono.just("Error: File not found");
            }
            return Mono.just(fileStorage.get(filename));
        }

        @Tool(name = "calculate", description = "Basic math: +, -, *, /")
        public Mono<String> calculate(@ToolParam(name = "expression", description = "Math expression") String expression) {
            System.out.println("[Tool] calculate " + expression);
            try {
                double result = evaluateExpression(expression);
                return Mono.just(expression + " = " + result);
            } catch (Exception e) {
                return Mono.just("Error: " + e.getMessage());
            }
        }

        private static double evaluateExpression(String expr) {
            expr = expr.replaceAll("\\s+", "");
            // Handle * and /
            while (expr.contains("*") || expr.contains("/")) {
                String[] parts = expr.split("(?=[*/])|(?<=[*/])");
                for (int i = 0; i < parts.length; i++) {
                    if (parts[i].equals("*") && i > 0 && i < parts.length - 1) {
                        double result = Double.parseDouble(parts[i - 1]) * Double.parseDouble(parts[i + 1]);
                        expr = expr.replaceFirst(parts[i - 1] + "\\*" + parts[i + 1], String.valueOf(result));
                        break;
                    } else if (parts[i].equals("/") && i > 0 && i < parts.length - 1) {
                        double result = Double.parseDouble(parts[i - 1]) / Double.parseDouble(parts[i + 1]);
                        expr = expr.replaceFirst(parts[i - 1] + "/" + parts[i + 1], String.valueOf(result));
                        break;
                    }
                }
            }
            // Handle + and -
            String[] terms = expr.split("(?=[+\\-])|(?<=[+\\-])");
            double result = 0;
            String operator = "+";
            for (String term : terms) {
                if (term.equals("+") || term.equals("-")) {
                    operator = term;
                } else if (!term.isEmpty()) {
                    double value = Double.parseDouble(term);
                    result = operator.equals("+") ? result + value : result - value;
                }
            }
            return result;
        }
    }

    public static void main(String[] args) {
        // 1. 创建模型
        DashScopeChatModel chatModel = DashScopeChatModel.builder()
                .apiKey(System.getenv("DASHSCOPE_API_KEY")) // API 密钥
                .modelName(MODEL_NAME) // 模型名称
                .endpointType(EndpointType.MULTIMODAL)
                .build();

        // 2. 注册工具
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(new PlanTools());

        // 3. 创建 PlanNotebook
        PlanNotebook planNotebook = PlanNotebook.builder().build();

        // 4. 创建执行计划可视化 Hook
        Hook planVisualizationHook = new Hook() {
                    @Override
                    public <T extends HookEvent> Mono<T> onEvent(T event) {
                        if (event instanceof PostActingEvent postActing) {
                            // 每次执行计划工具调用后打印计划状态
                            String toolName = postActing.getToolUse().getName();
                            String eventName = "After " + toolName;
                            Plan currentPlan = planNotebook.getCurrentPlan();
                            if (currentPlan == null) {
                                // 当前无执行计划
                                System.out.println("[" + eventName + "] No active plan");
                            } else {
                                // 当前有执行计划
                                System.out.println("\n" + "=".repeat(70));
                                System.out.println("PLAN STATE [" + eventName + "]");
                                System.out.println("=".repeat(70));
                                System.out.println("Plan: " + currentPlan.getName());
                                System.out.println("State: " + currentPlan.getState());
                                System.out.println("\nSubtasks:");

                                for (int i = 0; i < currentPlan.getSubtasks().size(); i++) {
                                    SubTask subtask = currentPlan.getSubtasks().get(i);
                                    String icon =
                                            switch (subtask.getState()) {
                                                case TODO -> "⏸️";
                                                case IN_PROGRESS -> "▶️";
                                                case DONE -> "✅";
                                                case ABANDONED -> "❌";
                                            };
                                    System.out.printf(
                                            "  %s [%d] %s - %s%n", icon, i, subtask.getName(), subtask.getState());
                                }
                                System.out.println("=".repeat(70) + "\n");
                            }
                        }
                        return Mono.just(event);
                    }
                };

        // 5. 创建智能体
        ReActAgent agent = ReActAgent.builder()
                        .name("PlanAgent")
                        .sysPrompt("""
                                你是一个有条理的助手。对于多步骤任务：
                                1. 使用 create_plan 工具制定计划
                                2. 逐一执行子任务
                                3. 每完成一个子任务后使用 finish_subtask 工具
                                4. 全部完成后调用 finish_plan 工具
                                """)
                        .model(chatModel)
                        .memory(new InMemoryMemory())
                        .toolkit(toolkit)
                        .maxIters(100)
                        .hooks(List.of(planVisualizationHook))
                        .planNotebook(planNotebook)
                        .build();

        // 交互
        String userInput = "计算一个矩形（长=10，宽=5）的面积，然后将结果保存到 'result.txt'，并通过读回该文件来验证。这是一个多步骤任务——请用计划来组织。";
        System.out.println("用户：" + userInput);
        Msg response = agent.call(Msg.builder()
                .role(MsgRole.USER)
                .content(TextBlock.builder().text(userInput).build())
                .build()
        ).block();
        // 执行结果
        System.out.println("\n助手: " + response.getTextContent());
    }
}

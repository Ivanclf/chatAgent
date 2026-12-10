package com.agent.agent.domain.tool;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 工具注册表：按名字统一注册与查找，本地工具与 MCP 工具都汇总到这里。
 *
 * <p>并发：注册只发生在启动期（Seeder / MCP 初始化），查找来自各请求线程，
 * 因此用 {@link ConcurrentHashMap} 即可，无需加锁。
 */
public final class ToolRegistry {

    /**
     * 与 OpenAI function calling 的名字约束一致。
     */
    private static final Pattern NAME_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final Map<String, Tool> tools = new ConcurrentHashMap<>();

    /**
     * 工具名是否合法。
     *
     * <p>与 OpenAI function calling 的名字约束一致；{@link #register} 与 MCP 工具注册共用，
     * 避免两处正则漂移。
     */
    public static boolean isValidName(String name) {
        return name != null && NAME_PATTERN.matcher(name).matches();
    }

    /**
     * 注册工具。重名、名字非法、必填字段为空都会抛异常，属启动期配置错误。
     *
     * @param tool 待注册工具，不能为 null
     * @throws IllegalArgumentException 名字不合规、description 或 schema 为空
     * @throws IllegalStateException    同名工具已注册
     */
    public void register(Tool tool) {
        Objects.requireNonNull(tool, "tool 不能为空");
        String name = tool.name();
        if (!isValidName(name)) {
            throw new IllegalArgumentException("工具名必须是 [A-Za-z0-9_-]{1,64}，实际为：" + name);
        }
        if (isBlank(tool.description())) {
            throw new IllegalArgumentException("工具 " + name + " 的 description 不能为空，模型靠它判断何时调用");
        }
        if (isBlank(tool.parametersSchema())) {
            throw new IllegalArgumentException("工具 " + name + " 的 parametersSchema 不能为空，无参数请返回 \"{}\"");
        }
        Tool previous = tools.putIfAbsent(name, tool);
        if (previous != null) {
            throw new IllegalStateException("工具名重复：" + name
                    + "（已注册的实现为 " + previous.getClass().getName() + "）");
        }
    }

    /**
     * 按名字取工具。
     *
     * @throws IllegalArgumentException 名字为空或未注册
     */
    public Tool get(String name) {
        Tool tool = (name == null) ? null : tools.get(name);
        if (tool == null) {
            throw new IllegalArgumentException("未注册的工具：" + name);
        }
        return tool;
    }

    /** 是否存在该工具。用于白名单校验这类「先问再做」的场景。 */
    public boolean contains(String name) {
        return name != null && tools.containsKey(name);
    }

    /** 全部工具，按名字排序；不可修改。 */
    public List<Tool> list() {
        return tools.values().stream()
                .sorted(Comparator.comparing(Tool::name))
                .toList();
    }

    /** 已注册工具数。 */
    public int size() {
        return tools.size();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}

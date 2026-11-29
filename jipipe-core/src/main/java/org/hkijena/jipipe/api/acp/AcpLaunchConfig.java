package org.hkijena.jipipe.api.acp;

import com.fasterxml.jackson.annotation.JsonGetter;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonSetter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Launch configuration for an ACP agent process: the command line to spawn,
 * optional environment variables, and whether the process inherits the JVM
 * environment.
 * <p>
 * This is a settings object: it is serialized by JIPipe's Jackson 2 stack and
 * persisted with the user's agent catalog. The {@code id} is a stable string
 * literal (catalog agents use the {@code acp:agent:<name>} pattern) that is
 * persisted in saved configurations: it is never derived from the command.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AcpLaunchConfig {
    private String id;
    private String name;
    private String command;
    private List<String> args = new ArrayList<>();
    private Map<String, String> env = new LinkedHashMap<>();
    private boolean inheritEnvironment = true;

    /** Creates an empty config. */
    public AcpLaunchConfig() {
    }

    /**
     * Creates a config from a whitespace-separated command line, e.g.
     * {@code "opencode --acp"} becomes command {@code opencode} with the
     * single argument {@code --acp}.
     * <p>
     * Limitation: the split is purely whitespace-based. Tokens that contain
     * spaces or embedded quotes (e.g. a quoted path) are not supported by
     * this factory; launch configs that need them must set command and args
     * directly via the setters.
     *
     * @param commandLine the command line to parse
     * @return the parsed config
     * @throws IllegalArgumentException if the command line is null or blank
     */
    public static AcpLaunchConfig opencode(String commandLine) {
        if (commandLine == null || commandLine.isBlank()) {
            throw new IllegalArgumentException("Command line must not be null or blank");
        }
        String[] tokens = commandLine.trim().split("\\s+");
        AcpLaunchConfig config = new AcpLaunchConfig();
        config.command = tokens[0];
        for (int i = 1; i < tokens.length; i++) {
            config.args.add(tokens[i]);
        }
        return config;
    }

    /** Copies this config. */
    public AcpLaunchConfig copy() {
        AcpLaunchConfig copy = new AcpLaunchConfig();
        copy.id = this.id;
        copy.name = this.name;
        copy.command = this.command;
        copy.args = new ArrayList<>(this.args);
        copy.env = new LinkedHashMap<>(this.env);
        copy.inheritEnvironment = this.inheritEnvironment;
        return copy;
    }

    /**
     * Returns a copy of this config with a different command line.
     *
     * @param newCommand  the new command
     * @param newArgs     the new arguments
     * @return the new config
     */
    public AcpLaunchConfig withCommand(String newCommand, String... newArgs) {
        AcpLaunchConfig copy = this.copy();
        copy.command = newCommand;
        copy.args = new ArrayList<>(List.of(newArgs));
        return copy;
    }

    @JsonGetter("id")
    public String getId() {
        return id;
    }

    @JsonSetter("id")
    public void setId(String id) {
        this.id = id;
    }

    @JsonGetter("name")
    public String getName() {
        return name;
    }

    @JsonSetter("name")
    public void setName(String name) {
        this.name = name;
    }

    @JsonGetter("command")
    public String getCommand() {
        return command;
    }

    @JsonSetter("command")
    public void setCommand(String command) {
        this.command = command;
    }

    @JsonGetter("args")
    public List<String> getArgs() {
        return args;
    }

    @JsonSetter("args")
    public void setArgs(List<String> args) {
        this.args = args == null ? new ArrayList<>() : new ArrayList<>(args);
    }

    @JsonGetter("env")
    public Map<String, String> getEnv() {
        return env;
    }

    @JsonSetter("env")
    public void setEnv(Map<String, String> env) {
        this.env = env == null ? new LinkedHashMap<>() : new LinkedHashMap<>(env);
    }

    @JsonGetter("inheritEnvironment")
    public boolean isInheritEnvironment() {
        return inheritEnvironment;
    }

    @JsonSetter("inheritEnvironment")
    public void setInheritEnvironment(boolean inheritEnvironment) {
        this.inheritEnvironment = inheritEnvironment;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        if (id != null) {
            sb.append("[").append(id).append("] ");
        }
        sb.append(command);
        for (String arg : args) {
            sb.append(' ').append(arg);
        }
        return sb.toString();
    }
}

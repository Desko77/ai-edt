/*
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The internal launch seam of one ephemeral login run.
 * <p>
 * It mints the run-local directory, composes the fixed launch contract from validated parts and
 * derives the run's two file names from the minted directory. Nothing is started here and the
 * class is not public: the live 1C route stays closed until it is proved through actual 1C.
 * No credential exists anywhere in this contract - only a loopback port, a run key, the adapter
 * version, the run directory and an optional list-form navigation.
 * </p>
 * <p>
 * The directory is minted, never named by a caller: a caller that could name it could point the
 * run's state and stop files at any existing directory. The 1C side validates only the fixed
 * shape of the contract it receives; it cannot tell a minted directory from another one, and it
 * is not asked to.
 * </p>
 */
final class EphemeralLoginLaunch
{
    /** The first token of the launch contract; the 1C side refuses anything else. */
    static final String CONTRACT_MARKER = "EphemeralAttach";

    /** The run's state file, derived from the minted directory with a fixed name. */
    static final String STATE_FILE_NAME = "ai-edt-ephemeral-state.json";

    /** The run's stop flag, derived from the minted directory with a fixed name. */
    static final String STOP_FILE_NAME = "ai-edt-ephemeral-stop.flag";

    /** The documented launch parameter the contract travels in. */
    static final String LAUNCH_PARAMETER = "/C";

    private static final int MAX_KEY_LENGTH = 64;

    private static final int MAX_OBJECT_NAME_LENGTH = 200;

    private static final String ACTION_PREFIX = "OpenList:";

    /** Letters, digits, {@code '_'} and {@code '-'}, with {@code '.'} only between them. */
    private static final Pattern RUN_KEY = Pattern
        .compile("[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*", Pattern.UNICODE_CHARACTER_CLASS); //$NON-NLS-1$

    /** A metadata name: dot-separated parts that start with a letter or {@code '_'}. */
    private static final Pattern OBJECT_NAME = Pattern
        .compile("[\\p{L}_][\\p{L}\\p{N}_]*(?:\\.[\\p{L}_][\\p{L}\\p{N}_]*)+", //$NON-NLS-1$
            Pattern.UNICODE_CHARACTER_CLASS);

    private final String runKey;

    private final Path runDirectory;

    private final String action;

    private EphemeralLoginLaunch(String runKey, Path runDirectory, String action)
    {
        this.runKey = runKey;
        this.runDirectory = runDirectory;
        this.action = action;
    }

    /**
     * Mints one run under the system temporary directory.
     *
     * @param runKey the one key the run is reported under
     * @param action the one controlled action, or {@code null} for none
     * @return the launch
     * @throws IOException when a part is refused or the directory cannot be minted
     */
    static EphemeralLoginLaunch mint(String runKey, String action) throws IOException
    {
        return mint(runKey, action, Path.of(System.getProperty("java.io.tmpdir"))); //$NON-NLS-1$
    }

    /**
     * Mints one run under the given base directory.
     *
     * @param runKey the one key the run is reported under
     * @param action the one controlled action, or {@code null} for none
     * @param baseDirectory the directory the run directory is minted under
     * @return the launch
     * @throws IOException when a part is refused or the directory cannot be minted
     */
    static EphemeralLoginLaunch mint(String runKey, String action, Path baseDirectory)
        throws IOException
    {
        String refusal = runKeyRefusal(runKey);
        if (refusal == null)
        {
            refusal = actionRefusal(action);
        }
        if (refusal != null)
        {
            throw new IOException(refusal);
        }
        Path runDirectory = Files.createTempDirectory(baseDirectory,
            "ai-edt-ephemeral-" + runKey + "-"); //$NON-NLS-1$
        String spelled = runDirectory.toString();
        if (spelled.indexOf(';') >= 0 || spelled.indexOf('=') >= 0)
        {
            // The contract is parsed by these two signs; a directory that carries one cannot
            // be spelled in it, and the empty directory is not left behind.
            Files.deleteIfExists(runDirectory);
            throw new IOException("The run directory cannot be spelled in the launch contract.");
        }
        return new EphemeralLoginLaunch(runKey, runDirectory, action);
    }

    /**
     * Why a run key is not admitted.
     *
     * @param runKey the key a caller proposes
     * @return the refusal sentence, or {@code null} when the key is admitted
     */
    static String runKeyRefusal(String runKey)
    {
        if (runKey == null || runKey.isEmpty() || runKey.length() > MAX_KEY_LENGTH)
        {
            return "A run key is 1 to " + MAX_KEY_LENGTH + " characters."; //$NON-NLS-1$
        }
        if (!RUN_KEY.matcher(runKey).matches())
        {
            return "A run key is made of letters, digits, '_' and '-', with '.' only between them."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Why an action is not admitted. The only action kind is one list-form navigation.
     *
     * @param action the action a caller proposes, or {@code null} for none
     * @return the refusal sentence, or {@code null} when the action is admitted
     */
    static String actionRefusal(String action)
    {
        if (action == null)
        {
            return null;
        }
        if (!action.startsWith(ACTION_PREFIX))
        {
            return "An action is one list-form navigation spelled OpenList:<metadata name>."; //$NON-NLS-1$
        }
        String objectName = action.substring(ACTION_PREFIX.length());
        if (objectName.isEmpty() || objectName.length() > MAX_OBJECT_NAME_LENGTH
            || !OBJECT_NAME.matcher(objectName).matches())
        {
            return "An action names a dot-separated metadata name of at most " //$NON-NLS-1$
                + MAX_OBJECT_NAME_LENGTH + " characters, without separators."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The fixed launch contract the manager role reads from its launch parameter.
     *
     * @param relayPort the loopback port the manager role connects to
     * @return the contract
     * @throws IllegalArgumentException when the port is not a TCP port
     */
    String contract(int relayPort)
    {
        if (relayPort < 1 || relayPort > 65535)
        {
            throw new IllegalArgumentException("The relay port is out of the TCP range: " + relayPort); //$NON-NLS-1$
        }
        StringBuilder contract = new StringBuilder(CONTRACT_MARKER)
            .append(";Port=").append(relayPort) //$NON-NLS-1$
            .append(";Key=").append(runKey) //$NON-NLS-1$
            .append(";Adapter=").append(EphemeralLoginSession.ADAPTER_VERSION) //$NON-NLS-1$
            .append(";RunDir=").append(runDirectory); //$NON-NLS-1$
        if (action != null)
        {
            contract.append(";Action=").append(action); //$NON-NLS-1$
        }
        return contract.toString();
    }

    /**
     * The manager role's command: the caller's base command, then the contract as the
     * documented launch parameter, spelled the way this plugin's own 1C route spells it.
     *
     * @param baseCommand the executable first, then its arguments
     * @param relayPort the loopback port the manager role connects to
     * @return the command
     */
    List<String> managerCommand(List<String> baseCommand, int relayPort)
    {
        if (baseCommand == null || baseCommand.isEmpty())
        {
            throw new IllegalArgumentException("The manager role needs a base command."); //$NON-NLS-1$
        }
        List<String> command = new ArrayList<>(baseCommand);
        command.add(LAUNCH_PARAMETER);
        command.add(contract(relayPort));
        return List.copyOf(command);
    }

    /** @return the one run key */
    String runKey()
    {
        return runKey;
    }

    /** @return the minted run directory, the only place this run's files live */
    Path runDirectory()
    {
        return runDirectory;
    }

    /** @return the state file the 1C side appends its evidence to */
    Path stateFile()
    {
        return runDirectory.resolve(STATE_FILE_NAME);
    }

    /** @return the stop flag the 1C side observes */
    Path stopFile()
    {
        return runDirectory.resolve(STOP_FILE_NAME);
    }

    /** @return the one controlled action, or empty for none */
    Optional<String> action()
    {
        return Optional.ofNullable(action);
    }

    /**
     * Requests the manager role to stop. The 1C side reads the flag's existence and never its
     * content; the owned release of the trees remains the guarantee, this is the graceful way.
     *
     * @throws IOException when the flag cannot be created
     */
    void requestStop() throws IOException
    {
        try
        {
            Files.createFile(stopFile());
        }
        catch (java.nio.file.FileAlreadyExistsException alreadyRequested)
        {
            // A repeated request is the same request.
        }
    }
}

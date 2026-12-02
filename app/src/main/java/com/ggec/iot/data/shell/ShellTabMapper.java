package com.ggec.iot.data.shell;

import com.ggec.iot.domain.shell.ShellDestination;
import com.ggec.iot.domain.shell.ShellTab;

import java.util.Objects;

public final class ShellTabMapper {

    public ShellTab toDomain(ShellTabRecord record) {
        return new ShellTab(ShellDestination.fromKey(Objects.requireNonNull(record, "record").key()));
    }
}

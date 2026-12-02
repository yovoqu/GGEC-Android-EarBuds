package com.ggec.iot.domain.shell;

import java.util.List;

public interface ShellRepository {

    List<ShellTab> loadTabs();
}

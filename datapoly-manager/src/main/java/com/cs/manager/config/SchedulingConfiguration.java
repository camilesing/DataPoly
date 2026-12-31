// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.config;

import org.springframework.context.annotation.*;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Configuration
public class SchedulingConfiguration implements SchedulingConfigurer {

    @Bean("managerTaskScheduler")
    public TaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler executor = new ThreadPoolTaskScheduler();
        executor.setPoolSize(10);
        executor.setThreadNamePrefix("scheduler-task-thread-");
        // no manual initialize(): Spring lifecycle initializes the bean once; calling it here
        // built a second internal executor and leaked the first
        // graceful shutdown: let running jobs finish on context close instead of dropping them
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        return executor;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar scheduledTaskRegistrar) {
        scheduledTaskRegistrar.setTaskScheduler(taskScheduler());
    }

    /**
     * Enum refreshes must reach the source one statement at a time: a single worker thread with
     * an unbounded queue, as required by the 参数枚举 refresh contract. Daemon + shutdownNow
     * keeps test contexts and graceful shutdown from waiting on a stuck source read.
     */
    @Bean(name = "dataTaskEnumRefreshExecutor", destroyMethod = "shutdownNow")
    public ExecutorService dataTaskEnumRefreshExecutor() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "data-task-enum-refresh");
            thread.setDaemon(true);
            return thread;
        });
    }

}

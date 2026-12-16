package neatlogic.module.process.schedule.plugin;

import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.process.dto.ProcessTaskStepTimerVo;
import neatlogic.framework.process.dto.ProcessTaskStepVo;
import neatlogic.framework.scheduler.core.JobBase;
import neatlogic.framework.scheduler.core.SchedulerManager;
import neatlogic.framework.scheduler.dto.JobObject;
import neatlogic.framework.scheduler.enums.JobLoadTriggerType;
import neatlogic.module.process.dao.mapper.processtask.ProcessTaskMapper;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import static org.junit.Assert.*;

public class ProcessTaskStepTimerCompleteJobTest {
    private final ProcessTaskStepTimerCompleteJob job = new ProcessTaskStepTimerCompleteJob();
    private JobObject scheduled;

    @Test
    public void successfulLoadDoesNotOverwriteBusinessTime() {
        Date planned = new Date(System.currentTimeMillis() + 60000);
        reload(planned, new Date(planned.getTime() + 1000), JobLoadTriggerType.INITIAL_CREATE);
        assertEquals(planned, scheduled.getBeginTime());
    }

    @Test
    public void skippedOrFailedLoadDoesNotClearBusinessTime() {
        Date planned = new Date(System.currentTimeMillis() + 60000);
        reload(planned, null, JobLoadTriggerType.SERVER_RESTART);
        assertEquals(planned, scheduled.getBeginTime());
    }

    @Test
    public void expiredTimerSchedulesImmediateCatchUpWithoutChangingOriginalTime() {
        long before = System.currentTimeMillis();
        reload(new Date(1), new Date(), JobLoadTriggerType.SERVER_RESTART);
        assertTrue(scheduled.getBeginTime().getTime() >= before);
        assertTrue(scheduled.getBeginTime().getTime() <= System.currentTimeMillis());
        assertEquals(Integer.valueOf(0), scheduled.getRepeatCount());
    }

    /** 重启时跳过执行时间为空的历史记录，保留原始定时器数据。 */
    @Test
    public void missingTriggerTimeSkipsLoading() {
        reload(null, null, JobLoadTriggerType.SERVER_RESTART);
        assertNull(scheduled);
    }

    /** 步骤已不存在时，只清理该步骤的定时器并卸载作业。 */
    @Test
    public void missingStepRemovesTimerAndUnloadsJob() throws Exception {
        verifyTimerCleanup(null);
    }

    /** 步骤未激活时，不应误删自动处理请求。 */
    @Test
    public void inactiveStepRemovesTimerAndUnloadsJob() throws Exception {
        ProcessTaskStepVo step = new ProcessTaskStepVo();
        step.setId(20L);
        step.setIsActive(0);
        verifyTimerCleanup(step);
    }

    // 仅允许按步骤 ID 删除定时器，记录删除和卸载的调用顺序。
    private void verifyTimerCleanup(ProcessTaskStepVo step) throws Exception {
        ProcessTaskStepTimerVo timer = new ProcessTaskStepTimerVo();
        timer.setProcessTaskStepId(20L);
        timer.setTriggerTime(new Date(1));
        List<String> calls = new ArrayList<>();
        job.processTaskMapper = (ProcessTaskMapper) Proxy.newProxyInstance(
                ProcessTaskMapper.class.getClassLoader(), new Class<?>[]{ProcessTaskMapper.class},
                (proxy, method, args) -> {
                    assertEquals(timer.getProcessTaskStepId(), args[0]);
                    switch (method.getName()) {
                        case "getProcessTaskStepTimerByProcessTaskStepId":
                            return timer;
                        case "getProcessTaskStepBaseInfoById":
                            return step;
                        case "deleteProcessTaskStepTimerByProcessTaskStepId":
                            calls.add("deleteTimer");
                            return 1;
                        default:
                            throw new AssertionError("非预期的 Mapper 调用：" + method.getName());
                    }
                });
        Object previous = ReflectionTestUtils.getField(JobBase.class, "schedulerManager");
        TenantContext.init("timer-test");
        try {
            JobObject jobObject = new JobObject.Builder("20", job.getGroupName(), job.getClassName(), "timer-test").build();
            // 模拟调度器，确认卸载的是当前步骤的作业。
            ReflectionTestUtils.setField(JobBase.class, "schedulerManager", new SchedulerManager() {
                @Override
                public boolean unloadJob(JobObject unloaded) {
                    assertSame(jobObject, unloaded);
                    calls.add("unloadJob");
                    return true;
                }
            });
            job.executeInternal(null, jobObject);
            assertEquals(List.of("deleteTimer", "unloadJob"), calls);
        } finally {
            ReflectionTestUtils.setField(JobBase.class, "schedulerManager", previous);
            TenantContext.get().release();
        }
    }

    private void reload(Date planned, Date loadResult, JobLoadTriggerType triggerType) {
        ProcessTaskStepTimerVo timer = new ProcessTaskStepTimerVo();
        timer.setProcessTaskStepId(20L);
        timer.setTriggerTime(planned);
        job.processTaskMapper = (ProcessTaskMapper) Proxy.newProxyInstance(
                ProcessTaskMapper.class.getClassLoader(), new Class<?>[]{ProcessTaskMapper.class},
                (proxy, method, args) -> {
                    // 加载只允许读取定时器，任何回写都会使测试失败。
                    assertEquals("getProcessTaskStepTimerByProcessTaskStepId", method.getName());
                    assertEquals(timer.getProcessTaskStepId(), args[0]);
                    return timer;
                });
        Object previous = ReflectionTestUtils.getField(JobBase.class, "schedulerManager");
        TenantContext.init("timer-test");
        try {
            ReflectionTestUtils.setField(JobBase.class, "schedulerManager", new SchedulerManager() {
                @Override
                public Date loadJob(JobObject jobObject, JobLoadTriggerType type) {
                    assertEquals(triggerType, type);
                    scheduled = jobObject;
                    return loadResult;
                }
            });
            job.reloadJob(new JobObject.Builder("20", job.getGroupName(), job.getClassName(), "timer-test").build(), triggerType);
            // 只有执行时间有效时才应提交调度。
            if (planned != null) {
                assertNotNull(scheduled);
            }
            assertSame(planned, timer.getTriggerTime());
        } finally {
            ReflectionTestUtils.setField(JobBase.class, "schedulerManager", previous);
            TenantContext.get().release();
        }
    }
}

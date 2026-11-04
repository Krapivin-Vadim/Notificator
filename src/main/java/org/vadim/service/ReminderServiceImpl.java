package org.vadim.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.quartz.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.vadim.Job.EmailNotificationJob;
import org.vadim.Job.NotificationType;
import org.vadim.Job.TelegramNotificationJob;
import org.vadim.Job.port.NotificationJob;
import org.vadim.config.security.port.SecurityUtils;
import org.vadim.dto.RemindCreateDto;
import org.vadim.dto.RemindCreationStatus;
import org.vadim.dto.RemindUpdateDto;
import org.vadim.entity.Account;
import org.vadim.entity.Reminder;
import org.vadim.exception.*;
import org.vadim.repository.AccountRepository;
import org.vadim.repository.ReminderRepository;
import org.vadim.service.port.ReminderService;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.stream.Stream;

@Slf4j
@Service
@RequiredArgsConstructor
public class ReminderServiceImpl implements ReminderService {
    private final String REMIND_ID_KEY = "remindId";

    private final AccountRepository accountRepository;
    private final SecurityUtils securityUtils;
    private final ReminderRepository reminderRepository;
    private final Scheduler scheduler;

    @Override
    @Transactional
    public void createRemind(RemindCreateDto remindCreateDto) {
        Long accountId = securityUtils.getAccountIdFromToken();
        Account acc = accountRepository.findById(accountId).orElseThrow(() -> new AccountNotFoundException(accountId));
        log.info("User with id={} creates new remind", accountId);
        Reminder reminder = new Reminder();
        reminder.setAccount(acc);
        reminder.setTitle(remindCreateDto.title());
        reminder.setDescription(remindCreateDto.description());
        reminder.setNotifyTime(remindCreateDto.remindAt().toInstant());
        log.info("Saving new remind for user {}", accountId);
        reminderRepository.save(reminder);
        log.debug("New remind created {}", reminder);

        var email = createJob(reminder, EmailNotificationJob.class, NotificationType.EMAIL);
        var telegram = acc.getTelegram() != null ?
                createJob(reminder, TelegramNotificationJob.class, NotificationType.TELEGRAM) :
                RemindCreationStatus.FAILED;

        if(email.equals(telegram) && email.equals(RemindCreationStatus.FAILED)){
            reminderRepository.delete(reminder);
            log.debug("Delete new remind due to Quartz scheduler error {}", reminder);
            throw new RemindCreationException(reminder.getId());
        }
    }

    @Override
    @Transactional
    public void deleteRemind(Long remindId) throws SchedulerException {
        Long userId = securityUtils.getAccountIdFromToken();
        Reminder reminder = reminderRepository.findById(remindId).orElseThrow(() -> new RemindNotFoundException(remindId));
        if (!reminder.getAccount().getId().equals(userId)){
            throw new NotEnoughRightsException();
        }
        reminderRepository.delete(reminder);
        List<JobKey> jobKeys = List.of(
                buildJobKey(userId, remindId, NotificationType.EMAIL),
                buildJobKey(userId, remindId, NotificationType.TELEGRAM)
        );
        for (JobKey jobKey : jobKeys) {
            boolean res = scheduler.deleteJob(jobKey);
            if (!res) {
                log.warn("Fail during removing job {}", jobKey);
                continue;
            }
            log.info("Successfully deleted job {}", jobKey);
        }
        log.info("Remind with id {} was deleted", remindId);
    }

    @Transactional
    @Override
    public void updateRemind(RemindUpdateDto remindUpdateDto) {
        Long userId = securityUtils.getAccountIdFromToken();
        Long remindId = remindUpdateDto.id();
        Reminder reminder = reminderRepository.findById(remindId).orElseThrow(() -> new RemindNotFoundException(remindId));
        if (!reminder.getAccount().getId().equals(userId)) throw new NotEnoughRightsException();

        OffsetDateTime newNotifyAt = remindUpdateDto.newNotifyAt();
        if (newNotifyAt != null)
            Stream.of(NotificationType.EMAIL, NotificationType.TELEGRAM)
                    .forEach(type -> updateRemindNotificationTime(reminder, newNotifyAt, type));

        String newTitle = remindUpdateDto.newTitle();
        if (newTitle != null) {
            if (!StringUtils.hasText(newTitle)) throw new NotificationServiceException(
                    "У напоминания обязательно должно быть название", HttpStatus.BAD_REQUEST);
            reminder.setTitle(newTitle);
        }

        String newDesc = remindUpdateDto.newDescription();
        if (newDesc != null) reminder.setDescription(newDesc);
    }

    private RemindCreationStatus createJob(Reminder reminder,
                           Class<? extends NotificationJob> notificationJobClass,
                           NotificationType notificationType) {
        log.info("Creating new {} notification job for remind {}", notificationType, reminder.getId());
        JobKey jobKey = buildJobKey(reminder.getAccount().getId(), reminder.getId(), notificationType);

        TriggerKey triggerKey = new TriggerKey(
                reminder.getId().toString(),
                reminder.getAccount().getId() + "_" + notificationType);

        JobDetail jobDetail = JobBuilder.newJob(notificationJobClass)
                .withIdentity(jobKey)
                .usingJobData(REMIND_ID_KEY, reminder.getId())
                .build();

        Trigger trigger = TriggerBuilder.newTrigger()
                .withIdentity(triggerKey)
                .forJob(jobKey)
                .startAt(reminder.getNotifyTime())
                .build();
        log.info("Scheduling new {} notification job for remind {}", notificationType, reminder.getId());
        try{
            scheduler.scheduleJob(jobDetail, trigger);
            return RemindCreationStatus.SUCCESS;
        } catch (SchedulerException e) {
            log.error(e.getMessage());
            return RemindCreationStatus.FAILED;
        }
    }

    private JobKey buildJobKey(Long userId, Long remindId, NotificationType type){
        AbstractKey key = buildAbstractKey(userId, remindId, type);
        return JobKey.jobKey(key.name, key.group);
    }

    private TriggerKey buildTriggerKey(Long userId, Long remindId, NotificationType type){
        AbstractKey key = buildAbstractKey(userId, remindId, type);
        return TriggerKey.triggerKey(key.name, key.group);
    }

    private AbstractKey buildAbstractKey(Long userId, Long remindId, NotificationType type){
        return new AbstractKey(remindId.toString(), userId.toString() + "_" + type);
    }

    private void updateRemindNotificationTime(Reminder reminder, OffsetDateTime newNotifyAt, NotificationType type) {
        TriggerKey key = buildTriggerKey(
                reminder.getAccount().getId(),
                reminder.getId(),
                type
        );

        try {
            Trigger trigger = scheduler.getTrigger(key);

            Trigger newTrigger = TriggerBuilder.newTrigger()
                    .startAt(newNotifyAt.toInstant())
                    .build();

            scheduler.rescheduleJob(key, newTrigger);
        } catch (SchedulerException e) {
            log.error("Quartz scheduler error while remind update");
            throw new RemindUpdateException(reminder.getId());
        }

    }

    private record AbstractKey(
            String name,
            String group
    ){}
}

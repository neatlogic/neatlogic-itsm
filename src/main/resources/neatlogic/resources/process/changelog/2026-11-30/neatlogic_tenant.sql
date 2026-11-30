ALTER TABLE `channel_user`
    ADD PRIMARY KEY (`user_uuid`, `channel_uuid`);
ALTER TABLE `channel_user`
DROP INDEX `user_channel_index`;

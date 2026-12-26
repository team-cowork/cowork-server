package com.cowork.channel.domain.channelRolePolicy.projection

import org.springframework.data.jpa.repository.JpaRepository

interface TeamRoleMemberTombstoneRepository : JpaRepository<TeamRoleMemberTombstone, String>

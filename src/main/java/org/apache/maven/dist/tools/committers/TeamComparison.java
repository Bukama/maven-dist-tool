/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.maven.dist.tools.committers;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.apache.maven.dist.tools.committers.MavenCommittersRepository.Committer;
import org.apache.maven.model.Developer;

/**
 * Compare the members of the Apache LDAP groups with the team list of the Maven parent POM and the known GitHub
 * accounts, and check the order of the team list.
 *
 * @param missingInPom members of a LDAP group, which are not listed in the POM, or PMC members not listed as such
 * @param notInLdap persons listed as PMC member or committer in the POM, but not member of the LDAP group
 * @param emeritusInLdap persons listed as emeritus in the POM, but still member of a LDAP group
 * @param missingGithubAccounts members of a LDAP group without an entry in the list of GitHub accounts
 * @param githubAccountsNotInLdap entries in the list of GitHub accounts, which are not member of a LDAP group
 * @param wrongOrder entries in the POM, which have to be moved to get the expected order: by role, then by Apache id
 */
record TeamComparison(
        List<Member> missingInPom,
        List<Member> notInLdap,
        List<Member> emeritusInLdap,
        List<Member> missingGithubAccounts,
        List<Member> githubAccountsNotInLdap,
        List<Member> wrongOrder) {

    private static final String NONE = "-";

    private static final Comparator<Developer> POM_ORDER =
            Comparator.comparingInt(TeamComparison::roleRank).thenComparing(Developer::getId);

    /**
     * Person with a difference between LDAP and the POM or the GitHub accounts.
     *
     * @param id the Apache id
     * @param name the name
     * @param ldapGroup the most privileged LDAP group
     * @param details the role in the POM, the GitHub account or the expected position, depending on the list
     */
    record Member(String id, String name, String ldapGroup, String details) {}

    static TeamComparison of(
            Collection<Committer> ldapMembers, List<Developer> pomMembers, Map<String, String> githubAccounts) {
        Map<String, Committer> ldap =
                ldapMembers.stream().collect(Collectors.toMap(Committer::id, Function.identity()));
        Map<String, Developer> pom =
                pomMembers.stream().collect(Collectors.toMap(Developer::getId, Function.identity(), (a, b) -> a));

        TeamComparison result = new TeamComparison(
                new ArrayList<>(),
                new ArrayList<>(),
                new ArrayList<>(),
                new ArrayList<>(),
                new ArrayList<>(),
                wrongOrder(pomMembers, ldap));

        for (Committer committer : ldap.values()) {
            Developer developer = pom.get(committer.id());
            if (developer != null && isEmeritus(developer)) {
                result.emeritusInLdap.add(member(committer, developer));
            } else if (developer == null || committer.pmc() && !isPmc(developer)) {
                result.missingInPom.add(member(committer, developer));
            }
            if (!githubAccounts.containsKey(committer.id())) {
                result.missingGithubAccounts.add(
                        new Member(committer.id(), name(committer, developer), ldapGroup(committer), NONE));
            }
        }

        for (Developer developer : pom.values()) {
            Committer committer = ldap.get(developer.getId());
            if (!isEmeritus(developer) && (committer == null || isPmc(developer) && !committer.pmc())) {
                result.notInLdap.add(member(committer, developer));
            }
        }

        githubAccounts.forEach((id, account) -> {
            if (!ldap.containsKey(id)) {
                result.githubAccountsNotInLdap.add(
                        new Member(id, name(null, pom.get(id)), NONE, account.isBlank() ? NONE : account));
            }
        });

        Comparator<Member> byId = Comparator.comparing(Member::id);
        result.missingInPom.sort(byId);
        result.notInLdap.sort(byId);
        result.emeritusInLdap.sort(byId);
        result.missingGithubAccounts.sort(byId);
        result.githubAccountsNotInLdap.sort(byId);
        return result;
    }

    /**
     * Find the smallest set of entries to move, so that a single misplaced entry does not affect its neighbours: these
     * are all entries not belonging to the longest subsequence which is already sorted.
     */
    private static List<Member> wrongOrder(List<Developer> developers, Map<String, Committer> ldap) {
        int size = developers.size();
        // length of the longest sorted subsequence starting at the given index, and the index of its next entry
        int[] length = new int[size];
        int[] next = new int[size];
        int start = size;
        for (int i = size - 1; i >= 0; i--) {
            length[i] = 1;
            next[i] = size;
            for (int j = i + 1; j < size; j++) {
                if (length[j] + 1 > length[i] && POM_ORDER.compare(developers.get(i), developers.get(j)) <= 0) {
                    length[i] = length[j] + 1;
                    next[i] = j;
                }
            }
            if (start == size || length[i] >= length[start]) {
                start = i;
            }
        }

        List<Developer> sorted = developers.stream().sorted(POM_ORDER).toList();
        List<Member> result = new ArrayList<>();
        int expected = start;
        for (int i = 0; i < size; i++) {
            if (i == expected) {
                expected = next[i];
            } else {
                Developer developer = developers.get(i);
                int position = sorted.indexOf(developer);
                result.add(new Member(
                        developer.getId(),
                        developer.getName(),
                        ldapGroup(ldap.get(developer.getId())),
                        position == 0
                                ? "first entry"
                                : "after " + sorted.get(position - 1).getId()));
            }
        }
        return result;
    }

    private static int roleRank(Developer developer) {
        if (isEmeritus(developer)) {
            return 3;
        }
        if (developer.getRoles().contains("PMC Chair")) {
            return 0;
        }
        return isPmc(developer) ? 1 : 2;
    }

    private static boolean isPmc(Developer developer) {
        // PMC Chair or PMC Member
        return developer.getRoles().stream().anyMatch(role -> role.startsWith("PMC"));
    }

    private static boolean isEmeritus(Developer developer) {
        return developer.getRoles().contains("Emeritus");
    }

    private static Member member(Committer committer, Developer developer) {
        String id = committer != null ? committer.id() : developer.getId();
        String pomRole = developer == null ? NONE : String.join(", ", developer.getRoles());
        return new Member(id, name(committer, developer), ldapGroup(committer), pomRole);
    }

    private static String name(Committer committer, Developer developer) {
        if (developer != null) {
            return developer.getName();
        }
        return committer == null ? NONE : committer.names().stream().findFirst().orElse(NONE);
    }

    private static String ldapGroup(Committer committer) {
        if (committer == null) {
            return NONE;
        }
        return committer.pmc() ? "maven-pmc" : "maven";
    }
}

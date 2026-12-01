import { ScheduleClient } from '../schedule/client';
import { Env } from '../types';

export interface SyncWindowSlot {
  target: 'rksi' | 'others';
  startMinuteMsk: number; // inclusive
  endMinuteMsk: number;   // inclusive
  lookbackMinutes: number;
}

export interface SyncDispatchReport {
  moscowTime: string;
  rksi: string;
  others: string;
  dispatchedTarget: 'all' | 'rksi' | 'others' | null;
}

// Слоты проверяются с запасом после нативных кронов GitHub Actions (:23/:43):
// если GitHub запустился сам в своё окно или уже обновил meta.json — повторного запуска не будет.
const SYNC_SLOTS: SyncWindowSlot[] = [
  // Утренний полный синк: 07:30 – 08:29 МСК (GitHub cron: 07:23 МСК)
  { target: 'rksi', startMinuteMsk: 7 * 60 + 30, endMinuteMsk: 8 * 60 + 29, lookbackMinutes: 90 },
  { target: 'others', startMinuteMsk: 7 * 60 + 30, endMinuteMsk: 8 * 60 + 29, lookbackMinutes: 90 },

  // Дневные и вечерние синки замен РКСИ: 10:30, 13:30, 16:30, 19:30 МСК (+59 мин окно)
  { target: 'rksi', startMinuteMsk: 10 * 60 + 30, endMinuteMsk: 11 * 60 + 29, lookbackMinutes: 90 },
  { target: 'rksi', startMinuteMsk: 13 * 60 + 30, endMinuteMsk: 14 * 60 + 29, lookbackMinutes: 90 },
  { target: 'rksi', startMinuteMsk: 16 * 60 + 30, endMinuteMsk: 17 * 60 + 29, lookbackMinutes: 90 },
  { target: 'rksi', startMinuteMsk: 19 * 60 + 30, endMinuteMsk: 20 * 60 + 29, lookbackMinutes: 90 },

  // Вечерний синк остальных вузов: 18:45 – 19:44 МСК (GitHub cron: 18:43 МСК)
  { target: 'others', startMinuteMsk: 18 * 60 + 45, endMinuteMsk: 19 * 60 + 44, lookbackMinutes: 90 }
];

interface WorkflowRunDto {
  id: number;
  status: string;
  conclusion: string | null;
  event: string;
  created_at: string;
}

interface WorkflowJobDto {
  name: string;
  status: string;
  conclusion: string | null;
}

const ACTIVE_STATUSES = new Set(['queued', 'in_progress', 'waiting', 'requested', 'pending']);

export class SmartSyncDispatcher {
  constructor(
    private env: Env,
    private schedule: ScheduleClient
  ) {}

  async ensureSynced(nowMs = Date.now()): Promise<SyncDispatchReport> {
    const mskDate = new Date(nowMs + 3 * 3600 * 1000);
    const hour = mskDate.getUTCHours();
    const minute = mskDate.getUTCMinutes();
    const minuteOfDay = hour * 60 + minute;
    const moscowTime = `${String(hour).padStart(2, '0')}:${String(minute).padStart(2, '0')} MSK`;

    const rksiSlot = SYNC_SLOTS.find(
      s => s.target === 'rksi' && minuteOfDay >= s.startMinuteMsk && minuteOfDay <= s.endMinuteMsk
    );
    const othersSlot = SYNC_SLOTS.find(
      s => s.target === 'others' && minuteOfDay >= s.startMinuteMsk && minuteOfDay <= s.endMinuteMsk
    );

    if (!rksiSlot && !othersSlot) {
      return { moscowTime, rksi: 'outside_window', others: 'outside_window', dispatchedTarget: null };
    }

    if (!this.env.GH_DISPATCH_TOKEN) {
      console.warn('[SmartSync] GH_DISPATCH_TOKEN is not configured; skipping GitHub dispatch check.');
      return {
        moscowTime,
        rksi: rksiSlot ? 'missing_token' : 'outside_window',
        others: othersSlot ? 'missing_token' : 'outside_window',
        dispatchedTarget: null
      };
    }

    const repo = this.env.GH_REPO || 'whatrushki/schedule';
    const workflow = this.env.GH_SYNC_WORKFLOW || 'schedule-sync.yml';

    let rksiState = rksiSlot ? 'pending_check' : 'outside_window';
    let othersState = othersSlot ? 'pending_check' : 'outside_window';

    let needRksi = false;
    let needOthers = false;

    if (rksiSlot) {
      const fresh = await this.isMetaFresh('rksi', nowMs - rksiSlot.lookbackMinutes * 60_000);
      if (fresh) {
        rksiState = 'already_synced_meta';
      } else {
        needRksi = true;
      }
    }

    if (othersSlot) {
      // Проверяем два разных вуза из others (быстрый sfedu и крупный dgtu), чтобы убедиться, что матрица уже отработала
      const thresholdMs = nowMs - othersSlot.lookbackMinutes * 60_000;
      const [sfeduFresh, tvguFresh] = await Promise.all([
        this.isMetaFresh('sfedu', thresholdMs),
        this.isMetaFresh('tvgu', thresholdMs)
      ]);
      if (sfeduFresh && tvguFresh) {
        othersState = 'already_synced_meta';
      } else {
        needOthers = true;
      }
    }

    if (needRksi || needOthers) {
      const runs = await this.fetchRecentRuns(repo, workflow);
      if (!runs) {
        // Не удалось прочитать историю запусков GitHub — не рискуем дублировать запуск
        if (needRksi) rksiState = 'github_api_error';
        if (needOthers) othersState = 'github_api_error';
        needRksi = false;
        needOthers = false;
      } else {
        const minThresholdMs = nowMs - 90 * 60_000;
        const candidateRuns = runs.filter(r => {
          const createdMs = Date.parse(r.created_at);
          return ACTIVE_STATUSES.has(r.status) || (!Number.isNaN(createdMs) && createdMs >= minThresholdMs);
        });

        const jobsByRun = new Map<number, WorkflowJobDto[]>();
        for (const run of candidateRuns) {
          const jobs = await this.fetchRunJobs(repo, run.id);
          if (jobs) jobsByRun.set(run.id, jobs);
        }

        if (needRksi && rksiSlot) {
          const rksiAlreadyCovered = this.hasTargetCoveredInRuns(
            candidateRuns,
            jobsByRun,
            nowMs - rksiSlot.lookbackMinutes * 60_000,
            job => job.name === 'Sync RKSI & Deploy'
          );
          if (rksiAlreadyCovered) {
            rksiState = 'covered_by_github_run';
            needRksi = false;
          }
        }

        if (needOthers && othersSlot) {
          const othersAlreadyCovered = this.hasTargetCoveredInRuns(
            candidateRuns,
            jobsByRun,
            nowMs - othersSlot.lookbackMinutes * 60_000,
            job => job.name.startsWith('Sync (') || job.name === 'Deploy Other Schedules to gh-pages'
          );
          if (othersAlreadyCovered) {
            othersState = 'covered_by_github_run';
            needOthers = false;
          }
        }
      }
    }

    let dispatchedTarget: 'all' | 'rksi' | 'others' | null = null;
    if (needRksi && needOthers) dispatchedTarget = 'all';
    else if (needRksi) dispatchedTarget = 'rksi';
    else if (needOthers) dispatchedTarget = 'others';

    if (dispatchedTarget) {
      const ok = await this.dispatchWorkflow(repo, workflow, dispatchedTarget);
      if (needRksi) rksiState = ok ? 'dispatched' : 'dispatch_failed';
      if (needOthers) othersState = ok ? 'dispatched' : 'dispatch_failed';
      if (!ok) dispatchedTarget = null;
    }

    const report: SyncDispatchReport = { moscowTime, rksi: rksiState, others: othersState, dispatchedTarget };
    console.log('[SmartSync]', JSON.stringify(report));
    return report;
  }

  private async isMetaFresh(institution: string, thresholdMs: number): Promise<boolean> {
    const meta = await this.schedule.fetchMeta(institution, true);
    if (!meta || !meta.lastSync) return false;
    if (meta.status?.toUpperCase() === 'FAILED') return false;
    const syncMs = Date.parse(meta.lastSync);
    return !Number.isNaN(syncMs) && syncMs >= thresholdMs;
  }

  private hasTargetCoveredInRuns(
    runs: WorkflowRunDto[],
    jobsByRun: Map<number, WorkflowJobDto[]>,
    thresholdMs: number,
    isTargetJob: (job: WorkflowJobDto) => boolean
  ): boolean {
    for (const run of runs) {
      const createdMs = Date.parse(run.created_at);
      const isActive = ACTIVE_STATUSES.has(run.status);
      const isRecent = !Number.isNaN(createdMs) && createdMs >= thresholdMs;
      if (!isActive && !isRecent) continue;

      // Если run только что создался и список jobs ещё не материализовался — считаем активным
      const jobs = jobsByRun.get(run.id);
      if (!jobs || jobs.length === 0) {
        if (isActive) return true;
        continue;
      }

      const matchingJobs = jobs.filter(isTargetJob);
      if (matchingJobs.length === 0) continue;

      const hasRunningOrSucceededJob = matchingJobs.some(job => {
        if (ACTIVE_STATUSES.has(job.status)) return true;
        return job.status === 'completed' && job.conclusion === 'success';
      });
      if (hasRunningOrSucceededJob) {
        return true;
      }
    }
    return false;
  }

  private githubHeaders(token: string): Record<string, string> {
    return {
      Authorization: `Bearer ${token}`,
      Accept: 'application/vnd.github+json',
      'X-GitHub-Api-Version': '2022-11-28',
      'User-Agent': 'WHAT-Schedule-Bot/2.0'
    };
  }

  private async fetchRecentRuns(repo: string, workflow: string): Promise<WorkflowRunDto[] | null> {
    try {
      const res = await fetch(
        `https://api.github.com/repos/${repo}/actions/workflows/${workflow}/runs?per_page=6`,
        { headers: this.githubHeaders(this.env.GH_DISPATCH_TOKEN!) }
      );
      if (!res.ok) {
        console.error('[SmartSync] Failed to list runs:', res.status, await res.text());
        return null;
      }
      const data: any = await res.json();
      return Array.isArray(data.workflow_runs) ? (data.workflow_runs as WorkflowRunDto[]) : [];
    } catch (e) {
      console.error('[SmartSync] Error fetching runs:', e);
      return null;
    }
  }

  private async fetchRunJobs(repo: string, runId: number): Promise<WorkflowJobDto[] | null> {
    try {
      const res = await fetch(
        `https://api.github.com/repos/${repo}/actions/runs/${runId}/jobs?per_page=20`,
        { headers: this.githubHeaders(this.env.GH_DISPATCH_TOKEN!) }
      );
      if (!res.ok) {
        console.error('[SmartSync] Failed to list jobs for run', runId, res.status);
        return null;
      }
      const data: any = await res.json();
      return Array.isArray(data.jobs) ? (data.jobs as WorkflowJobDto[]) : [];
    } catch (e) {
      console.error('[SmartSync] Error fetching jobs for run', runId, e);
      return null;
    }
  }

  private async dispatchWorkflow(
    repo: string,
    workflow: string,
    target: 'all' | 'rksi' | 'others'
  ): Promise<boolean> {
    try {
      const res = await fetch(
        `https://api.github.com/repos/${repo}/actions/workflows/${workflow}/dispatches`,
        {
          method: 'POST',
          headers: {
            ...this.githubHeaders(this.env.GH_DISPATCH_TOKEN!),
            'Content-Type': 'application/json'
          },
          body: JSON.stringify({
            ref: 'master',
            inputs: { target }
          })
        }
      );
      if (!res.ok) {
        console.error('[SmartSync] Failed to dispatch workflow:', res.status, await res.text());
        return false;
      }
      return true;
    } catch (e) {
      console.error('[SmartSync] Error dispatching workflow:', e);
      return false;
    }
  }
}

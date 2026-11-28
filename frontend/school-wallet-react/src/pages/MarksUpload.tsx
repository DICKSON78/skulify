import TableIcon from '../components/TableIcon';
import TableEmptyState from '../components/TableEmptyState';
import Icon from '../components/Icon';
import { useCallback, useEffect, useState } from 'react';
import { useAuth } from '../auth/AuthContext';
import Layout from '../components/Layout';
import PageHeader from '../components/PageHeader';
import { FormCard, Notice, StatTile, text } from '../components/ModuleUi';
import { academicsApi } from '../lib/api';

type Row = Record<string, unknown>;

const message = (reason: unknown): string =>
    reason instanceof Error ? reason.message : 'Request failed';

const rows = (value: unknown): Row[] => (Array.isArray(value) ? (value as Row[]) : []);

const num = (value: unknown): number => {
    const parsed = Number(value);
    return Number.isFinite(parsed) ? parsed : 0;
};

const statusLabel = (value: unknown): string => {
    const status = text(value);
    if (status === 'ARRANGED') return 'Arranged';
    if (status === 'SENT_TO_ACADEMIC') return 'Sent to academic';
    if (status === 'PUBLISHED') return 'Published';
    if (status === 'UPLOADED') return 'Uploaded';
    return text(value || 'Draft');
};

const statusClass = (value: unknown): string => {
    const status = text(value);
    if (status === 'PUBLISHED') return 'badge badge-success';
    if (status === 'SENT_TO_ACADEMIC') return 'badge badge-warning';
    if (status === 'ARRANGED') return 'badge badge-info';
    return 'badge badge-primary';
};

export default function MarksUpload() {
    const { user } = useAuth();
    const roles = user?.roles ?? [];
    const canManageWorkflow =
        roles.includes('CLASS_TEACHER')
        || roles.some((role) => ['HEAD_TEACHER', 'HEAD_MASTER', 'SECOND_MASTER', 'REGISTRAR', 'TENANT_ADMIN', 'SUPER_ADMIN'].includes(role));

    const [classes, setClasses] = useState<Row[]>([]);
    const [subjects, setSubjects] = useState<Row[]>([]);
    const [exams, setExams] = useState<Row[]>([]);
    const [students, setStudents] = useState<Row[]>([]);
    const [enrolments, setEnrolments] = useState<Row[]>([]);
    const [grades, setGrades] = useState<Row[]>([]);
    const [submissions, setSubmissions] = useState<Row[]>([]);
    const [cards, setCards] = useState<Row[]>([]);
    const [classId, setClassId] = useState('');
    const [subjectId, setSubjectId] = useState('');
    const [examId, setExamId] = useState('');
    const [examType, setExamType] = useState('TEST');
    const [term, setTerm] = useState('TERM_1');
    const [maxScore, setMaxScore] = useState('100');
    const [scores, setScores] = useState<Record<string, string>>({});
    const [remarks, setRemarks] = useState<Record<string, string>>({});
    const [notify, setNotify] = useState(true);
    const [templateFile, setTemplateFile] = useState<File | null>(null);
    const [importResult, setImportResult] = useState<Row | null>(null);
    const [uploaded, setUploaded] = useState(0);
    const [error, setError] = useState('');
    const [success, setSuccess] = useState('');

    const loadContext = useCallback(() => {
        return academicsApi
            .resultsContext<Row>({
                classId: classId || undefined,
                examType,
                term,
            })
            .then((data) => {
                setClasses(rows(data.classes));
                setSubjects(rows(data.subjects));
                setExams(rows(data.exams));
                setStudents(rows(data.students));
                setEnrolments(rows(data.enrolments));
                setGrades(rows(data.grades));
                setSubmissions(rows(data.submissions));
                setCards(rows(data.cards));
                setClassId((current) => current || text(data.selectedClassId));
                setSubjectId((current) => current || text(rows(data.subjects)[0]?.id));
            })
            .catch((reason) => setError(message(reason)));
    }, [classId, examType, term]);

    useEffect(() => {
        void loadContext();
    }, [loadContext]);

    const enrolledStudents = students.filter((student) =>
        enrolments.some(
            (row) => text(row.studentId) === text(student.id) && text(row.status) === 'ACTIVE',
        ),
    );

    const upload = async () => {
        setError('');
        setSuccess('');
        const entries = enrolledStudents
            .filter((student) => scores[text(student.id)] !== undefined && scores[text(student.id)] !== '')
            .map((student) => ({
                studentId: text(student.id),
                score: scores[text(student.id)],
                remarks: remarks[text(student.id)] ?? '',
            }));
        if (entries.length === 0) {
            setError('Enter at least one score before uploading.');
            return;
        }
        try {
            const saved = await academicsApi.uploadMarks<Row[]>({
                classId,
                subjectId,
                examType,
                term,
                maxScore,
                notify: String(notify),
                entries,
            });
            setUploaded(saved.length);
            setSuccess(`${saved.length} mark(s) saved for class-teacher review.`);
            setScores({});
            setRemarks({});
            await loadContext();
        } catch (reason) {
            setError(message(reason));
        }
    };

    const importTemplate = async () => {
        setError('');
        setSuccess('');
        if (!templateFile || !classId || !subjectId) {
            setError('Choose a class, subject and filled template before importing.');
            return;
        }
        const form = new FormData();
        form.append('file', templateFile);
        form.append('classId', classId);
        form.append('subjectId', subjectId);
        form.append('examType', examType);
        form.append('term', term);
        form.append('maxScore', maxScore);
        form.append('notify', String(notify));
        try {
            const result = await academicsApi.importMarks<Row>(form);
            setImportResult(result);
            setUploaded(num(result.grades));
            setSuccess(`${num(result.grades)} mark(s) imported and saved for class-teacher review.`);
            await loadContext();
        } catch (reason) {
            setError(message(reason));
        }
    };

    const workflowBody = {
        classId,
        ...(examId ? { examId } : {}),
        examType,
        term,
    };

    const arrange = async () => {
        setError('');
        setSuccess('');
        if (!classId) {
            setError('Choose a class before arranging results.');
            return;
        }
        try {
            const result = await academicsApi.arrangeResults<Row>(workflowBody);
            setSuccess(`${num(result.arranged)} result card(s) arranged. Review positions, then approve.`);
            await loadContext();
        } catch (reason) {
            setError(message(reason));
        }
    };

    const approve = async () => {
        setError('');
        setSuccess('');
        if (!classId) {
            setError('Choose a class before sending results.');
            return;
        }
        try {
            const result = await academicsApi.approveResults<Row>(workflowBody);
            setSuccess(`${num(result.sent)} result(s) sent to the academic office for publication.`);
            await loadContext();
        } catch (reason) {
            setError(message(reason));
        }
    };

    return (
        <Layout>
            <div className="space-y-4">
                <PageHeader
                    title="Upload Marks"
                    subtitle="Subject marks are uploaded here; the class teacher arranges positions and sends results to the academic office for publication."
                    icon="FileArrowUp"
                />
                <Notice error={error} success={success} />

                <div className="grid grid-cols-2 lg:grid-cols-4 gap-4">
                    <StatTile label="Students" value={enrolledStudents.length} icon="GraduationCap" tone="primary" footer="In the selected class" />
                    <StatTile label="Subjects" value={subjects.length} icon="Books" tone="info" footer="Available this term" />
                    <StatTile label="Scores entered" value={Object.values(scores).filter(Boolean).length} icon="PencilSimple" tone="warning" footer="Ready for upload" />
                    <StatTile label="Last upload" value={uploaded} icon="CheckCircle" tone="success" footer="Most recent marks saved" />
                </div>

                <FormCard title="Select assessment" icon="SlidersHorizontal">
                    <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-4">
                        <label className="block">
                            <span className="form-label">Class</span>
                            <select className="form-input w-full" value={classId} onChange={(event) => setClassId(event.target.value)}>
                                <option value="">Choose a class...</option>
                                {classes.map((row) => (
                                    <option key={text(row.id)} value={text(row.id)}>
                                        {text(row.name) || text(row.code)}
                                    </option>
                                ))}
                            </select>
                        </label>
                        <label className="block">
                            <span className="form-label">Subject</span>
                            <select className="form-input w-full" value={subjectId} onChange={(event) => setSubjectId(event.target.value)}>
                                <option value="">Choose a subject...</option>
                                {subjects.map((row) => (
                                    <option key={text(row.id)} value={text(row.id)}>
                                        {text(row.name) || text(row.code)}
                                    </option>
                                ))}
                            </select>
                        </label>
                        <label className="block">
                            <span className="form-label">Assessment type</span>
                            <input
                                className="form-input w-full"
                                value={examType}
                                onChange={(event) => setExamType(event.target.value.toUpperCase())}
                                placeholder="TEST / MID_TERM / FINAL"
                            />
                        </label>
                        <label className="block">
                            <span className="form-label">Term</span>
                            <select className="form-input w-full" value={term} onChange={(event) => setTerm(event.target.value)}>
                                <option value="TERM_1">Term 1</option>
                                <option value="TERM_2">Term 2</option>
                                <option value="TERM_3">Term 3</option>
                            </select>
                        </label>
                        <label className="block">
                            <span className="form-label">Maximum score</span>
                            <input
                                className="form-input w-full"
                                type="number"
                                min="1"
                                value={maxScore}
                                onChange={(event) => setMaxScore(event.target.value)}
                            />
                        </label>
                        <label className="mt-6 flex items-center gap-2 text-sm text-gray-700">
                            <input type="checkbox" checked={notify} onChange={(event) => setNotify(event.target.checked)} />
                            Notify guardians of uploaded marks
                        </label>
                    </div>
                </FormCard>

                {canManageWorkflow && (
                    <FormCard title="Class teacher result workflow" icon="Medal">
                        <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
                            <label className="block">
                                <span className="form-label">Exam</span>
                                <select className="form-input w-full" value={examId} onChange={(event) => setExamId(event.target.value)}>
                                    <option value="">Create / reuse from assessment</option>
                                    {exams.map((row) => (
                                        <option key={text(row.id)} value={text(row.id)}>
                                            {text(row.name) || text(row.code)}
                                        </option>
                                    ))}
                                </select>
                            </label>
                            <div className="flex items-end gap-3">
                                <button type="button" disabled={!classId} onClick={() => void arrange()} className="btn-primary flex-1 justify-center">
                                    <Icon name="ArrowsLeftRight" size={18} className="mr-2" /> Arrange
                                </button>
                                <button type="button" disabled={!classId} onClick={() => void approve()} className="btn-outline flex-1 justify-center">
                                    <Icon name="PaperPlaneTilt" size={18} className="mr-2" /> Approve &amp; send to academic
                                </button>
                            </div>
                        </div>

                        <div className="mt-5 overflow-x-auto">
                            <table className="min-w-full text-sm">
                                <thead>
                                    <tr className="text-left text-xs uppercase tracking-wider text-gray-500">
                                        <th className="py-2 pr-4"><span className="table-col"><TableIcon label="Subject" /><span>Subject</span></span></th>
                                        <th className="py-2 pr-4"><span className="table-col"><TableIcon label="Teacher" /><span>Teacher</span></span></th>
                                        <th className="py-2 pr-4"><span className="table-col"><TableIcon label="Assessment" /><span>Assessment</span></span></th>
                                        <th className="py-2 pr-4"><span className="table-col"><TableIcon label="Entries" /><span>Entries</span></span></th>
                                        <th className="py-2 pr-4"><span className="table-col"><TableIcon label="Average" /><span>Average</span></span></th>
                                        <th className="py-2"><span className="table-col"><TableIcon label="Status" /><span>Status</span></span></th>
                                    </tr>
                                </thead>
                                <tbody>
                                    {submissions.map((row, index) => (
                                        <tr key={`${text(row.subjectId)}-${text(row.examType)}-${index}`} className="border-t border-gray-100">
                                            <td className="py-2 pr-4 font-semibold"><div className="table-cell-content"><TableIcon label="Subject" value={row.subjectName} /><span className="min-w-0">{text(row.subjectName)}</span></div></td>
                                            <td className="py-2 pr-4"><div className="table-cell-content"><TableIcon label="Teacher" value={row.teacherName} /><span className="min-w-0">{text(row.teacherName)}</span></div></td>
                                            <td className="py-2 pr-4"><div className="table-cell-content"><TableIcon label="Assessment" value={row.examType} /><span className="min-w-0">{text(row.examType)} · {text(row.term)}</span></div></td>
                                            <td className="py-2 pr-4"><div className="table-cell-content"><TableIcon label="Entries" value={row.entries} /><span className="min-w-0">{num(row.entries)}</span></div></td>
                                            <td className="py-2 pr-4"><div className="table-cell-content"><TableIcon label="Average" value={row.average} /><span className="min-w-0">{num(row.average)}%</span></div></td>
                                            <td className="py-2"><div className="table-cell-content"><TableIcon label="Status" value={row.status} /><span className="min-w-0"><span className={statusClass(row.status)}>{statusLabel(row.status)}</span></span></div></td>
                                        </tr>
                                    ))}
                                    {submissions.length === 0 && (
                                        <TableEmptyState colSpan={6} message="No subject marks uploaded for this assessment yet." />
                                    )}
                                </tbody>
                            </table>
                        </div>

                        <div className="mt-5 overflow-x-auto">
                            <table className="min-w-full text-sm">
                                <thead>
                                    <tr className="text-left text-xs uppercase tracking-wider text-gray-500">
                                        <th className="py-2 pr-4"><span className="table-col"><TableIcon label="Position" /><span>Position</span></span></th>
                                        <th className="py-2 pr-4"><span className="table-col"><TableIcon label="Student" /><span>Student</span></span></th>
                                        <th className="py-2 pr-4"><span className="table-col"><TableIcon label="Average" /><span>Average</span></span></th>
                                        <th className="py-2 pr-4"><span className="table-col"><TableIcon label="Grade" /><span>Grade</span></span></th>
                                        <th className="py-2"><span className="table-col"><TableIcon label="Status" /><span>Status</span></span></th>
                                    </tr>
                                </thead>
                                <tbody>
                                    {cards.map((row) => (
                                        <tr key={text(row.id)} className="border-t border-gray-100">
                                            <td className="py-2 pr-4 font-bold text-primary"><div className="table-cell-content"><TableIcon label="Position" value={row.position} /><span className="min-w-0">{num(row.position)} / {num(row.classSize)}</span></div></td>
                                            <td className="py-2 pr-4 font-semibold"><div className="table-cell-content"><TableIcon label="Student" value={row.studentName} /><span className="min-w-0">{text(row.studentName)}</span></div></td>
                                            <td className="py-2 pr-4"><div className="table-cell-content"><TableIcon label="Average" value={row.average} /><span className="min-w-0">{num(row.average)}%</span></div></td>
                                            <td className="py-2 pr-4"><div className="table-cell-content"><TableIcon label="Grade" value={row.grade} /><span className="min-w-0"><span className="badge badge-info">{text(row.grade)}</span></span></div></td>
                                            <td className="py-2"><div className="table-cell-content"><TableIcon label="Status" value={row.status} /><span className="min-w-0"><span className={statusClass(row.status)}>{statusLabel(row.status)}</span></span></div></td>
                                        </tr>
                                    ))}
                                    {cards.length === 0 && (
                                        <TableEmptyState colSpan={5} message="Arrange the class to see positions." />
                                    )}
                                </tbody>
                            </table>
                        </div>
                    </FormCard>
                )}

                <FormCard title="Spreadsheet marks upload" icon="FileXls">
                    <p className="mb-4 text-sm text-gray-600">
                        Download the Excel-compatible template, fill the <strong>score</strong> column
                        for each student, then upload it. Marks are graded and saved for the class
                        teacher to arrange; nothing is published at this stage.
                    </p>
                    <div className="flex flex-wrap items-center gap-3">
                        <button type="button" onClick={() => void academicsApi.downloadMarksTemplate(classId, examType, term).catch((reason) => setError(message(reason)))} className="btn-outline">
                            <Icon name="DownloadSimple" size={18} className="mr-2" /> Download template
                        </button>
                        <label className="flex items-center gap-2 text-sm text-gray-700">
                            <span className="form-label mb-0">Filled template</span>
                            <input
                                type="file"
                                accept=".csv,text/csv"
                                onChange={(event) => setTemplateFile(event.target.files?.[0] ?? null)}
                                className="form-input"
                            />
                        </label>
                        <button type="button" onClick={() => void importTemplate()} className="btn-primary">
                            <Icon name="FileArrowUp" size={18} className="mr-2" /> Import marks
                        </button>
                    </div>
                    {importResult && (
                        <p className="mt-3 text-sm text-gray-600">
                            {num(importResult.prepared)} draft result card(s) prepared. The class
                            teacher must arrange and approve them before publication.
                        </p>
                    )}
                </FormCard>

                <FormCard title="Student scores" icon="Table">
                    <div className="overflow-x-auto">
                        <table className="min-w-full text-sm">
                            <thead>
                                <tr className="text-left text-xs uppercase tracking-wider text-gray-500">
                                    <th className="py-2 pr-4"><span className="table-col"><TableIcon label="Student" /><span>Student</span></span></th>
                                    <th className="py-2 pr-4"><span className="table-col"><TableIcon label="Code" /><span>Code</span></span></th>
                                    <th className="py-2 pr-4"><span className="table-col"><TableIcon label="Score" /><span>Score / {maxScore}</span></span></th>
                                    <th className="py-2"><span className="table-col"><TableIcon label="Comment" /><span>Comment</span></span></th>
                                </tr>
                            </thead>
                            <tbody>
                                {enrolledStudents.map((student) => (
                                    <tr key={text(student.id)} className="border-t border-gray-100">
                                        <td className="py-2 pr-4 font-semibold text-gray-900"><div className="table-cell-content"><TableIcon label="Student" value={text(student.name) || text(student.studentCode)} /><span className="min-w-0">{text(student.name) || text(student.studentCode)}</span></div></td>
                                        <td className="py-2 pr-4 font-mono text-xs text-gray-500"><div className="table-cell-content"><TableIcon label="Code" value={student.studentCode} /><span className="min-w-0">{text(student.studentCode)}</span></div></td>
                                        <td className="py-2 pr-4"><div className="table-cell-content"><TableIcon label="Score" value={scores[text(student.id)]} /><span className="min-w-0">
                                            <input
                                                className="form-input w-28"
                                                type="number"
                                                min="0"
                                                max={maxScore}
                                                value={scores[text(student.id)] ?? ''}
                                                onChange={(event) =>
                                                    setScores((current) => ({ ...current, [text(student.id)]: event.target.value }))
                                                }
                                                placeholder="—"
                                            />
                                        </span></div></td>
                                        <td className="py-2"><div className="table-cell-content"><TableIcon label="Comment" value={remarks[text(student.id)]} /><span className="min-w-0">
                                            <input
                                                className="form-input w-full"
                                                value={remarks[text(student.id)] ?? ''}
                                                onChange={(event) =>
                                                    setRemarks((current) => ({ ...current, [text(student.id)]: event.target.value }))
                                                }
                                                placeholder="Optional remark"
                                            />
                                        </span></div></td>
                                    </tr>
                                ))}
                                {enrolledStudents.length === 0 && (
                                    <TableEmptyState colSpan={4} message="No active enrolments found for this class." />
                                )}
                            </tbody>
                        </table>
                    </div>
                    <button
                        type="button"
                        disabled={!classId || !subjectId}
                        onClick={() => void upload()}
                        className="btn-primary mt-4"
                    >
                        <Icon name="FileArrowUp" size={18} className="mr-2" /> Upload marks
                    </button>
                </FormCard>

                <FormCard title="Recently recorded grades" icon="Receipt">
                    <div className="overflow-x-auto">
                        <table className="min-w-full text-sm">
                            <thead>
                                <tr className="text-left text-xs uppercase tracking-wider text-gray-500">
                                    <th className="py-2 pr-4"><span className="table-col"><TableIcon label="Assessment" /><span>Assessment</span></span></th>
                                    <th className="py-2 pr-4"><span className="table-col"><TableIcon label="Score" /><span>Score</span></span></th>
                                    <th className="py-2 pr-4"><span className="table-col"><TableIcon label="Grade" /><span>Grade</span></span></th>
                                    <th className="py-2"><span className="table-col"><TableIcon label="Term" /><span>Term</span></span></th>
                                </tr>
                            </thead>
                            <tbody>
                                {grades.slice(0, 20).map((row) => (
                                    <tr key={text(row.id)} className="border-t border-gray-100">
                                        <td className="py-2 pr-4 font-semibold"><div className="table-cell-content"><TableIcon label="Assessment" value={row.examType} /><span className="min-w-0">{text(row.examType)}</span></div></td>
                                        <td className="py-2 pr-4"><div className="table-cell-content"><TableIcon label="Score" value={row.score} /><span className="min-w-0">{text(row.score)} / {text(row.maxScore)}</span></div></td>
                                        <td className="py-2 pr-4"><div className="table-cell-content"><TableIcon label="Grade" value={row.grade} /><span className="min-w-0"><span className="badge badge-primary">{text(row.grade)}</span></span></div></td>
                                        <td className="py-2 text-gray-500"><div className="table-cell-content"><TableIcon label="Term" value={row.term} /><span className="min-w-0">{text(row.term)}</span></div></td>
                                    </tr>
                                ))}
                                {grades.length === 0 && (
                                    <TableEmptyState colSpan={4} message="No grades recorded yet." />
                                )}
                            </tbody>
                        </table>
                    </div>
                </FormCard>
            </div>
        </Layout>
    );
}

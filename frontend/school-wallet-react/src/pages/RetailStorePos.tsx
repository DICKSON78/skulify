import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import ExpiryChip from '../components/ExpiryChip';
import Icon from '../components/Icon';
import Layout from '../components/Layout';
import PageHeader from '../components/PageHeader';
import TableEmptyState from '../components/TableEmptyState';
import TableIcon from '../components/TableIcon';
import { Notice, money, text } from '../components/ModuleUi';
import {
    api,
    newIdempotencyKey,
    pocketMoneyApi,
    retailApi,
    type ApiError,
    type RetailRow,
} from '../lib/api';

type Row = RetailRow;
type CartLine = { productId: string; quantity: number };
type DetectedBarcode = { rawValue: string };
type BarcodeDetectorLike = { detect(source: HTMLVideoElement): Promise<DetectedBarcode[]> };
type BarcodeDetectorCtor = new (options?: { formats?: string[] }) => BarcodeDetectorLike;

const barcodeDetector = (): BarcodeDetectorCtor | undefined =>
    (window as Window & { BarcodeDetector?: BarcodeDetectorCtor }).BarcodeDetector;

const message = (reason: unknown): string =>
    reason instanceof Error ? reason.message : 'Request failed';

const num = (value: unknown): number => Number(value) || 0;

const slipMoney = (value: unknown): string =>
    num(value).toLocaleString('en-TZ');

const slipDate = (value: unknown): string => {
    if (!value) return '';
    const date = new Date(text(value));
    if (Number.isNaN(date.getTime())) return text(value);
    return date.toLocaleString('en-GB', {
        timeZone: 'Africa/Dar_es_Salaam',
        weekday: 'short',
        day: 'numeric',
        month: 'short',
        year: 'numeric',
        hour: '2-digit',
        minute: '2-digit',
        hour12: false,
    });
};

const asRows = (value: unknown): Row[] => {
    if (Array.isArray(value)) {
        return value.filter((entry): entry is Row => Boolean(entry) && typeof entry === 'object');
    }
    if (value && typeof value === 'object') {
        const wrapped = value as Row;
        const nested = wrapped.content ?? wrapped.items ?? wrapped.rows ?? wrapped.saleItems;
        if (Array.isArray(nested)) {
            return nested.filter((entry): entry is Row => Boolean(entry) && typeof entry === 'object');
        }
    }
    return [];
};

const studentName = (row: Row | undefined): string => {
    if (!row) return 'Student';
    return `${text(row.firstName)} ${text(row.lastName)}`.trim()
        || text(row.studentName)
        || text(row.studentCode)
        || 'Student';
};

const fingerprintOf = (preview: Row | null): string =>
    text(preview?.pricingFingerprint ?? preview?.fingerprint);

const extractPreview = (details: unknown): Row | null => {
    if (!details || typeof details !== 'object') {
        return null;
    }
    const wrapper = details as Row;
    const candidates = [wrapper.preview, wrapper.freshPreview, wrapper.details, wrapper];
    for (const candidate of candidates) {
        if (candidate && typeof candidate === 'object' && Array.isArray((candidate as Row).lines)) {
            return candidate as Row;
        }
    }
    return null;
};

export default function RetailStorePos() {
    const navigate = useNavigate();
    const [items, setItems] = useState<Row[]>([]);
    const [cards, setCards] = useState<Row[]>([]);
    const [students, setStudents] = useState<Row[]>([]);
    const [terminals, setTerminals] = useState<Row[]>([]);
    const [batches, setBatches] = useState<Row[]>([]);
    const [discounts, setDiscounts] = useState<Row[]>([]);
    const [scanOpen, setScanOpen] = useState(false);
    const [scanCode, setScanCode] = useState('');
    const [scanNote, setScanNote] = useState('');
    const [scanError, setScanError] = useState('');
    const [search, setSearch] = useState('');
    const [category, setCategory] = useState('');
    const [cart, setCart] = useState<CartLine[]>([]);
    const [discountCode, setDiscountCode] = useState('');
    const [preview, setPreview] = useState<Row | null>(null);
    const [previewLoading, setPreviewLoading] = useState(false);
    const [priceChanged, setPriceChanged] = useState(false);
    const [cardId, setCardId] = useState('');
    const [cardUid, setCardUid] = useState('');
    const [studentId, setStudentId] = useState('');
    const [terminalCode, setTerminalCode] = useState('');
    const [deviceKey, setDeviceKey] = useState('SKULIFY-DEMO-SENSOR-KEY');
    const [notes, setNotes] = useState('');
    const [receipt, setReceipt] = useState<Row | null>(null);
    const [returnSale, setReturnSale] = useState<Row | null>(null);
    const [returnLines, setReturnLines] = useState<Row[]>([]);
    const [returnQuantities, setReturnQuantities] = useState<Record<string, string>>({});
    const [returnDispositions, setReturnDispositions] = useState<Record<string, string>>({});
    const [returnReason, setReturnReason] = useState('');
    const [error, setError] = useState('');
    const [checkoutAlert, setCheckoutAlert] = useState('');
    const [success, setSuccess] = useState('');
    const [busy, setBusy] = useState(false);
    const checkoutKey = useRef<string | null>(null);
    const checkoutNonce = useRef<string | null>(null);
    const checkoutTimestamp = useRef<string | null>(null);
    const returnKey = useRef<string | null>(null);
    const searchRef = useRef<HTMLInputElement | null>(null);
    const checkoutButtonRef = useRef<HTMLButtonElement | null>(null);
    const videoRef = useRef<HTMLVideoElement | null>(null);
    const scanStreamRef = useRef<MediaStream | null>(null);
    const scanTimerRef = useRef<number | null>(null);
    const resolveCodeRef = useRef<(code: string) => void>(() => undefined);

    const resetCheckoutIdentity = () => {
        checkoutKey.current = null;
        checkoutNonce.current = null;
        checkoutTimestamp.current = null;
    };

    const load = useCallback(() => {
        api.list<Row>('store-items', 0, 200, '')
            .then((page) => setItems(page.content.filter((row) => row.active !== false)))
            .catch((reason) => setError(message(reason)));
        pocketMoneyApi.cards<Row[]>()
            .then((rows) => {
                setCards(rows);
                const preferred = rows.find((row) => text(row.status) === 'ACTIVE') ?? rows[0];
                setCardId((current) => current || text(preferred?.id));
                setStudentId((current) => current || text(preferred?.studentId));
            })
            .catch(() => undefined);
        api.list<Row>('students', 0, 200, '')
            .then((page) => setStudents(page.content))
            .catch(() => undefined);
        retailApi.terminals<Row[]>()
            .then((rows) => {
                setTerminals(asRows(rows));
                setTerminalCode((current) => current || text(asRows(rows)[0]?.code));
            })
            .catch(() => pocketMoneyApi.terminals<Row[]>()
                .then((rows) => {
                    setTerminals(asRows(rows));
                    setTerminalCode((current) => current || text(asRows(rows)[0]?.code));
                })
                .catch(() => undefined));
        retailApi.batches<Row[]>()
            .then((rows) => setBatches(asRows(rows)))
            .catch(() => undefined);
        retailApi.discounts<Row[]>()
            .then((rows) => setDiscounts(asRows(rows)))
            .catch(() => undefined);
    }, []);

    useEffect(() => {
        load();
    }, [load]);

    useEffect(() => {
        let active = true;
        if (cart.length === 0) {
            setPreview(null);
            setPreviewLoading(false);
            return;
        }
        setPreviewLoading(true);
        retailApi.preview<Row>({
            items: cart,
            ...(discountCode.trim() ? { discountCode: discountCode.trim() } : {}),
        })
            .then((result) => {
                if (!active) return;
                setPreview(result);
                setPriceChanged(false);
            })
            .catch((reason) => {
                if (!active) return;
                setPreview(null);
                setError(`Preview failed: ${message(reason)}`);
            })
            .finally(() => {
                if (active) setPreviewLoading(false);
            });
        return () => {
            active = false;
        };
    }, [cart, discountCode]);

    const selectCard = (id: string) => {
        resetCheckoutIdentity();
        setCardId(id);
        const card = cards.find((row) => text(row.id) === id);
        setStudentId(text(card?.studentId));
    };

    const addItem = (id: string, clearSearch = false) => {
        if (!id) return;
        resetCheckoutIdentity();
        setCart((current) => {
            const existing = current.find((line) => line.productId === id);
            if (existing) {
                return current.map((line) =>
                    line.productId === id ? { ...line, quantity: line.quantity + 1 } : line);
            }
            return [...current, { productId: id, quantity: 1 }];
        });
        if (clearSearch) setSearch('');
        setPriceChanged(false);
        setError('');
    };

    const changeQuantity = (id: string, quantity: number) => {
        resetCheckoutIdentity();
        setCart((current) => current
            .map((line) => line.productId === id ? { ...line, quantity } : line)
            .filter((line) => line.quantity > 0));
        setPriceChanged(false);
    };

    const stopCamera = useCallback(() => {
        if (scanTimerRef.current !== null) {
            window.clearInterval(scanTimerRef.current);
            scanTimerRef.current = null;
        }
        scanStreamRef.current?.getTracks().forEach((track) => track.stop());
        scanStreamRef.current = null;
        if (videoRef.current) videoRef.current.srcObject = null;
    }, []);

    const closeScan = useCallback(() => {
        setScanOpen(false);
        stopCamera();
    }, [stopCamera]);

    const resolveCode = useCallback((raw: string) => {
        const code = raw.trim();
        if (!code) {
            setScanError('Enter a SKU or barcode first.');
            return;
        }
        const needle = code.toLowerCase();
        const product = items.find((row) => [row.sku, row.barcode, row.code, row.productCode]
            .some((candidate) => text(candidate).trim().toLowerCase() === needle));
        if (!product) {
            setScanError(`No product matches ${code}. Check the code and try again.`);
            return;
        }
        setScanError('');
        addItem(text(product.id), true);
        closeScan();
    }, [items, addItem, closeScan]);
    resolveCodeRef.current = resolveCode;

    const openScan = () => {
        setScanCode('');
        setScanError('');
        setScanNote('Starting camera preview...');
        setScanOpen(true);
    };

    useEffect(() => {
        if (!scanOpen) {
            stopCamera();
            return;
        }
        let active = true;
        const Detector = barcodeDetector();
        if (!Detector || !navigator.mediaDevices?.getUserMedia) {
            setScanNote('Camera scanning is not available here. Enter the SKU or barcode manually.');
            return () => stopCamera();
        }
        navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment' } })
            .then((stream) => {
                if (!active) {
                    stream.getTracks().forEach((track) => track.stop());
                    return;
                }
                scanStreamRef.current = stream;
                if (videoRef.current) {
                    videoRef.current.srcObject = stream;
                    void videoRef.current.play().catch(() => undefined);
                }
                setScanNote('Point the camera at a barcode, or enter the code below.');
                const detector = new Detector({
                    formats: ['ean_13', 'ean_8', 'upc_a', 'code_128', 'code_39', 'qr_code'],
                });
                scanTimerRef.current = window.setInterval(() => {
                    const video = videoRef.current;
                    if (!video || video.readyState < 2) return;
                    void detector.detect(video)
                        .then((codes) => {
                            const raw = codes[0]?.rawValue;
                            if (raw) resolveCodeRef.current(raw);
                        })
                        .catch(() => undefined);
                }, 400);
            })
            .catch(() => {
                if (active) {
                    setScanNote('Camera access was denied or no camera was found. Enter the code manually.');
                }
            });
        return () => {
            active = false;
            stopCamera();
        };
    }, [scanOpen, stopCamera]);

    useEffect(() => stopCamera, [stopCamera]);

    useEffect(() => {
        if (receipt || returnSale || checkoutAlert || scanOpen) return;
        const handleShortcut = (event: KeyboardEvent) => {
            if (event.altKey || event.ctrlKey || event.metaKey) return;
            const target = event.target as HTMLElement | null;
            const typing = Boolean(target && (
                ['INPUT', 'TEXTAREA', 'SELECT'].includes(target.tagName) || target.isContentEditable));
            if (event.key === '/' && !typing) {
                event.preventDefault();
                searchRef.current?.focus();
            }
            if (event.key === 'F2') {
                event.preventDefault();
                checkoutButtonRef.current?.focus();
                checkoutButtonRef.current?.scrollIntoView?.({ block: 'center' });
            }
        };
        window.addEventListener('keydown', handleShortcut);
        return () => window.removeEventListener('keydown', handleShortcut);
    }, [receipt, returnSale, checkoutAlert, scanOpen]);

    const openReceipt = (sale: Row) => {
        const id = text(sale.id);
        if (!id) {
            setReceipt(sale);
            return;
        }
        retailApi.receipt<Row>(id)
            .then((detail) => setReceipt({ ...sale, ...detail, id }))
            .catch(() => setReceipt(sale));
    };

    const closeReceipt = () => {
        setReceipt(null);
    };

    const closeCheckoutAlert = () => {
        setCheckoutAlert('');
    };

    const checkout = async () => {
        if (!cart.length || !studentId || !cardUid || !terminalCode) {
            setError('Choose a student card, a terminal and at least one item before checkout.');
            return;
        }
        const key = checkoutKey.current ?? newIdempotencyKey();
        checkoutKey.current = key;
        const nonce = checkoutNonce.current ?? newIdempotencyKey();
        checkoutNonce.current = nonce;
        const requestTimestamp = checkoutTimestamp.current ?? new Date().toISOString();
        checkoutTimestamp.current = requestTimestamp;
        setError('');
        setSuccess('');
        setBusy(true);
        try {
            const result = await retailApi.createSale<Row>(key, {
                studentId,
                cardUid,
                terminalCode,
                deviceKey,
                items: cart.map((line) => ({ productId: line.productId, quantity: line.quantity })),
                ...(discountCode.trim() ? { discountCode: discountCode.trim() } : {}),
                ...(fingerprintOf(preview) ? { pricingFingerprint: fingerprintOf(preview) } : {}),
                ...(notes.trim() ? { notes: notes.trim() } : {}),
                nonce,
                requestTimestamp,
            });
            let detailed: Row = result;
            if (text(result.id)) {
                try {
                    const receiptDetail = await retailApi.receipt<Row>(text(result.id));
                    detailed = { ...result, ...receiptDetail, id: text(result.id) };
                } catch {
                    detailed = result;
                }
            }
            setReceipt(detailed);
            setSuccess(Boolean(result.replayed)
                ? 'This checkout was already recorded. The original receipt is shown.'
                : 'Sale posted to the Pocket Money ledger and stock updated.');
            resetCheckoutIdentity();
            setCart([]);
            setDiscountCode('');
            setNotes('');
            setPriceChanged(false);
            load();
        } catch (reason) {
            const failure = reason as ApiError;
            const detail = message(reason);
            const insufficientBalance = failure.code === 'INSUFFICIENT_FUNDS'
                || failure.code === 'INSUFFICIENT_BALANCE'
                || detail.includes('Wallet does not have enough balance')
                || detail.toLowerCase().includes('insufficient pocket money balance');
            if (insufficientBalance) {
                setCheckoutAlert(detail || 'Wallet does not have enough balance for this movement');
                setError('');
            } else if (failure.code === 'PRICE_CHANGED' || detail.includes('PRICE_CHANGED')) {
                const fresh = extractPreview(failure.details);
                if (fresh) {
                    setPreview(fresh);
                    setPriceChanged(true);
                }
                resetCheckoutIdentity();
                setError('Prices changed. Review the updated total, then confirm again.');
            } else {
                setError(detail);
            }
        } finally {
            setBusy(false);
        }
    };

    const openReturn = (sale: Row) => {
        const id = text(sale.id);
        if (!id) {
            setError('This sale cannot be returned without a reference.');
            return;
        }
        setError('');
        setSuccess('');
        returnKey.current = null;
        retailApi.sale<Row>(id)
            .then((detail) => {
                const lines = asRows(detail.items ?? detail.lines ?? detail.saleItems ?? sale.items);
                setReturnSale({ ...detail, id });
                setReturnLines(lines);
                const quantities: Record<string, string> = {};
                lines.forEach((line) => {
                    quantities[text(line.saleItemId ?? line.id)] = String(line.quantity ?? 1);
                });
                setReturnQuantities(quantities);
                setReturnDispositions({});
                setReturnReason('');
            })
            .catch((reason) => setError(message(reason)));
    };

    const closeReturn = () => {
        setReturnSale(null);
        setReturnLines([]);
        returnKey.current = null;
    };

    const submitReturn = async () => {
        if (!returnSale) return;
        const id = text(returnSale.id);
        const lines = returnLines
            .map((line) => {
                const lineId = text(line.saleItemId ?? line.id);
                return {
                    saleItemId: lineId,
                    quantity: num(returnQuantities[lineId]),
                    disposition: returnDispositions[lineId] ?? 'RESTOCK',
                };
            })
            .filter((line) => line.saleItemId && line.quantity > 0);
        if (lines.length === 0) {
            setError('Enter a quantity for at least one item to return.');
            return;
        }
        const key = returnKey.current ?? newIdempotencyKey();
        returnKey.current = key;
        setError('');
        setSuccess('');
        setBusy(true);
        try {
            const result = await retailApi.returnSale<Row>(id, key, {
                items: lines,
                ...(returnReason.trim() ? { reason: returnReason.trim() } : {}),
            });
            setSuccess(Boolean(result.replayed)
                ? 'This return was already recorded.'
                : 'Return recorded. Stock and the Pocket Money wallet are updated.');
            returnKey.current = null;
            setReturnSale(null);
            setReturnLines([]);
            setReturnReason('');
            load();
            openReceipt({ id });
        } catch (reason) {
            setError(message(reason));
        } finally {
            setBusy(false);
        }
    };

    const term = search.trim().toLowerCase();
    const categories = Array.from(new Set(
        items.map((row) => text(row.category)).filter(Boolean),
    )).slice(0, 8);
    const visibleProducts = items
        .filter((row) => !category || text(row.category) === category)
        .filter((row) => !term
            || [row.sku, row.name, row.category].some((value) => text(value).toLowerCase().includes(term)))
        .slice(0, 24);
    const suggestions = items
        .filter((row) => !term
            || [row.sku, row.name, row.category].some((value) => text(value).toLowerCase().includes(term)))
        .slice(0, 6);
    const previewLines = asRows(preview?.lines);
    const receiptLines = asRows(receipt?.items ?? receipt?.lines ?? receipt?.saleItems);
    const previewTotal = preview ? num(preview.total) : 0;
    const cartCount = cart.reduce((sum, line) => sum + line.quantity, 0);
    const selectedCard = cards.find((row) => text(row.id) === cardId);
    const selectedStudent = students.find((row) => text(row.id) === text(selectedCard?.studentId)
        || text(row.id) === studentId);
    const canCheckout = Boolean(cart.length && studentId && cardUid && terminalCode);
    const activeDiscounts = discounts.filter((row) => {
        if (text(row.status).toUpperCase() !== 'ACTIVE') return false;
        const expiresAt = text(row.expiresAt);
        if (!expiresAt) return true;
        const expiry = new Date(expiresAt);
        return !Number.isNaN(expiry.getTime()) && expiry.getTime() > Date.now();
    });
    const batchesByProduct = useMemo(() => {
        const grouped = new Map<string, Row[]>();
        batches.forEach((batch) => {
            const productKey = text(batch.productId);
            if (!productKey) return;
            const list = grouped.get(productKey) ?? [];
            list.push(batch);
            grouped.set(productKey, list);
        });
        grouped.forEach((list) => list.sort((a, b) =>
            text(a.expiryDate || '9999').localeCompare(text(b.expiryDate || '9999'))));
        return grouped;
    }, [batches]);

    return (
        <Layout>
            <div className="space-y-4">
                <PageHeader
                    title="POS Checkout"
                    subtitle="Scan a student card, price the basket and settle through Pocket Money"
                    icon="Scan"
                    badge={<span className="badge badge-primary">{cartCount} in basket</span>}
                />
                <Notice error={error} success={success} />

                <div className="retail-workbench">
                    <section className="retail-panel" aria-label="Product browser">
                        <div className="retail-panel-header">
                            <h2 className="retail-panel-title">
                                <span className="icon-tile"><Icon name="Basket" size={18} /></span>
                                Choose products
                            </h2>
                            <span className="retail-panel-hint">Tap a product or scan its SKU</span>
                        </div>
                        <div className="retail-panel-body">
                            <div className="retail-search-row">
                                <Icon name="MagnifyingGlass" size={18} className="text-muted" />
                                <input
                                    ref={searchRef}
                                    className="form-input"
                                    value={search}
                                    onChange={(event) => setSearch(event.target.value)}
                                    onKeyDown={(event) => {
                                        if (event.key === 'Enter' && suggestions[0]) {
                                            event.preventDefault();
                                            addItem(text(suggestions[0].id), true);
                                        }
                                    }}
                                    placeholder="Scan barcode or search by name / SKU..."
                                    aria-label="Scan or search products"
                                />
                                <button type="button" className="btn-outline" onClick={openScan}>
                                    <Icon name="Barcode" size={16} className="mr-2" /> Scan barcode
                                </button>
                            </div>
                            <p className="retail-shortcut-hint">Press / to search · F2 to checkout</p>

                            {categories.length > 0 && (
                                <div className="retail-flow-steps mt-3">
                                    <button
                                        type="button"
                                        className={`retail-flow-step ${!category ? 'retail-flow-step-active' : ''}`}
                                        onClick={() => setCategory('')}
                                    >
                                        All
                                    </button>
                                    {categories.map((value) => (
                                        <button
                                            key={value}
                                            type="button"
                                            className={`retail-flow-step ${category === value ? 'retail-flow-step-active' : ''}`}
                                            onClick={() => setCategory(value)}
                                        >
                                            {value}
                                        </button>
                                    ))}
                                </div>
                            )}

                            {suggestions.length > 0 && term && (
                                <div className="mt-3 flex flex-wrap gap-2">
                                    {suggestions.map((row) => (
                                        <button
                                            key={text(row.id)}
                                            type="button"
                                            className="btn-outline btn-xs"
                                            onClick={() => addItem(text(row.id), true)}
                                            title={`${text(row.name)} · ${money(row.price)}`}
                                        >
                                            <Icon name="Plus" size={14} className="mr-1" />
                                            {text(row.sku) || text(row.name)}
                                        </button>
                                    ))}
                                </div>
                            )}

                            <div className="retail-product-grid mt-4">
                                {visibleProducts.map((row) => (
                                    <article className="retail-product-tile" key={text(row.id)}>
                                        <div className="retail-product-top">
                                            <span className="retail-product-icon"><Icon name="Package" size={18} /></span>
                                            <span className={`badge ${num(row.stockQuantity) <= num(row.reorderLevel) ? 'badge-warning' : 'badge-success'}`}>
                                                {num(row.stockQuantity) <= num(row.reorderLevel) ? 'Low' : 'In stock'}
                                            </span>
                                        </div>
                                        <div className="min-w-0">
                                            <p className="retail-product-name" title={text(row.name)}>{text(row.name) || 'Product'}</p>
                                            <p className="retail-product-meta">{text(row.category) || 'Store item'} · {text(row.sku)}</p>
                                        </div>
                                        <p className="retail-product-price">{money(row.price)}</p>
                                        <div className="retail-product-stock">
                                            <span>{text(row.stockQuantity)} available</span>
                                            <button
                                                type="button"
                                                className="btn-primary btn-xs"
                                                onClick={() => addItem(text(row.id))}
                                                aria-label={`Add ${text(row.name)} to basket`}
                                            >
                                                <Icon name="Plus" size={14} className="mr-1" /> Add
                                            </button>
                                        </div>
                                    </article>
                                ))}
                                {visibleProducts.length === 0 && (
                                    <div className="retail-alert retail-alert-info col-span-full">
                                        <Icon name="Info" size={16} />
                                        <span>No products match that scan or category. Try another SKU or name.</span>
                                    </div>
                                )}
                            </div>
                        </div>
                    </section>

                    <section className="retail-panel retail-cart-panel" aria-label="Checkout basket">
                        <div className="retail-panel-header">
                            <h2 className="retail-panel-title">
                                <span className="icon-tile"><Icon name="CashRegister" size={18} /></span>
                                Checkout
                            </h2>
                            <span className="badge badge-primary">{cartCount} items</span>
                        </div>
                        <div className="retail-panel-body">
                            <div className="space-y-3">
                                <label className="block">
                                    <span className="form-label">Card UID (scan / tap)</span>
                                    <div className="retail-search-row">
                                        <span className="retail-product-icon"><Icon name="Scan" size={18} /></span>
                                        <input
                                            className="form-input font-mono"
                                            value={cardUid}
                                            onChange={(event) => { resetCheckoutIdentity(); setCardUid(event.target.value); }}
                                            placeholder="SKUL-NFC-0001"
                                            aria-label="Student card UID"
                                        />
                                    </div>
                                    <span className="retail-panel-hint">Tap the card or enter the full UID</span>
                                </label>

                                <div className="retail-keyval-grid">
                                    <div className="retail-keyval">
                                        <span>Student</span>
                                        <strong>{selectedStudent ? studentName(selectedStudent) : 'Choose below'}</strong>
                                    </div>
                                    <div className="retail-keyval">
                                        <span>Terminal</span>
                                        <strong className="font-mono">{text(terminalCode) || 'Not selected'}</strong>
                                    </div>
                                </div>

                                <div className="grid grid-cols-1 gap-3">
                                    <label className="block">
                                        <span className="form-label">Student card</span>
                                        <select className="form-input w-full" value={cardId} onChange={(event) => selectCard(event.target.value)}>
                                            <option value="">Scan a card or choose manually...</option>
                                            {cards.map((row) => (
                                                <option key={text(row.id)} value={text(row.id)}>
                                                    {text(row.uidLabel) || text(row.uid)} · {text(row.status)}
                                                </option>
                                            ))}
                                        </select>
                                    </label>
                                    <label className="block">
                                        <span className="form-label">Student</span>
                                        <select className="form-input w-full" value={studentId} onChange={(event) => { resetCheckoutIdentity(); setStudentId(event.target.value); }}>
                                            <option value="">Choose student...</option>
                                            {students.map((row) => (
                                                <option key={text(row.id)} value={text(row.id)}>
                                                    {studentName(row)} · {text(row.studentCode)}
                                                </option>
                                            ))}
                                        </select>
                                    </label>
                                    <label className="block">
                                        <span className="form-label">Terminal</span>
                                        <select className="form-input w-full" value={terminalCode} onChange={(event) => { resetCheckoutIdentity(); setTerminalCode(event.target.value); }}>
                                            <option value="">Choose terminal...</option>
                                            {terminals.map((row) => (
                                                <option key={text(row.id)} value={text(row.code)}>
                                                    {text(row.code)} · {text(row.merchantCode)}
                                                </option>
                                            ))}
                                        </select>
                                    </label>
                                </div>

                                <details className="text-xs text-muted">
                                    <summary className="cursor-pointer">Sensor device key</summary>
                                    <input
                                        className="form-input mt-2 w-full"
                                        value={deviceKey}
                                        onChange={(event) => { resetCheckoutIdentity(); setDeviceKey(event.target.value); }}
                                        placeholder="Sensor device key"
                                    />
                                </details>
                            </div>

                            <div className="mt-5">
                                <div className="flex items-center justify-between gap-2">
                                    <h3 className="section-label">Basket</h3>
                                    {previewLoading && <span className="retail-panel-hint">Repricing...</span>}
                                </div>
                                <div className="retail-cart-list mt-2">
                                    {cart.map((line) => {
                                        const priced = previewLines.find((row) => text(row.productId) === line.productId);
                                        const product = items.find((row) => text(row.id) === line.productId);
                                        const unitPrice = num(priced?.unitPrice ?? product?.price);
                                        const productBatches = batchesByProduct.get(line.productId) ?? [];
                                        const availableStock = priced?.availableStock !== undefined
                                            ? num(priced.availableStock)
                                            : product ? num(product.stockQuantity) : null;
                                        const lowStock = availableStock !== null
                                            && availableStock <= Math.max(line.quantity, num(product?.reorderLevel));
                                        return (
                                            <div className="retail-cart-row" key={line.productId}>
                                                <div className="retail-cart-row-main">
                                                    <strong>{text(priced?.name ?? product?.name) || 'Product'}</strong>
                                                    <span>{text(priced?.sku ?? product?.sku)} · {money(unitPrice)} each</span>
                                                    <div className="retail-qty-control mt-2">
                                                        <button type="button" className="action-btn" onClick={() => changeQuantity(line.productId, line.quantity - 1)} aria-label={`Decrease ${text(product?.name)} quantity`}>
                                                            <Icon name="Minus" size={14} />
                                                        </button>
                                                        <input
                                                            className="form-input"
                                                            type="number"
                                                            min="1"
                                                            value={line.quantity}
                                                            onChange={(event) => changeQuantity(line.productId, Number(event.target.value))}
                                                            aria-label={`Quantity for ${text(priced?.name ?? product?.name)}`}
                                                        />
                                                        <button type="button" className="action-btn" onClick={() => changeQuantity(line.productId, line.quantity + 1)} aria-label={`Increase ${text(product?.name)} quantity`}>
                                                            <Icon name="Plus" size={14} />
                                                        </button>
                                                        <button type="button" className="action-btn" onClick={() => changeQuantity(line.productId, 0)} aria-label={`Remove ${text(product?.name)} from basket`}>
                                                            <Icon name="Trash" size={14} />
                                                        </button>
                                                    </div>
                                                    {(productBatches.length > 0 || lowStock) && (
                                                        <div className="retail-cart-warnings">
                                                            {productBatches.slice(0, 2).map((batch) => (
                                                                <ExpiryChip
                                                                    key={text(batch.batchNumber) || text(batch.id)}
                                                                    expiryDate={text(batch.expiryDate)}
                                                                    quantity={num(batch.quantityRemaining ?? batch.quantity)}
                                                                />
                                                            ))}
                                                            {lowStock && (
                                                                <span className="retail-stock-chip">only {availableStock} left</span>
                                                            )}
                                                        </div>
                                                    )}
                                                </div>
                                                <div className="text-right">
                                                    <strong className="block text-sm">{money(priced?.lineTotal ?? unitPrice * line.quantity)}</strong>
                                                    <span className="retail-panel-hint">Stock {text(priced?.availableStock ?? product?.stockQuantity ?? '—')}</span>
                                                </div>
                                            </div>
                                        );
                                    })}
                                    {cart.length === 0 && (
                                        <div className="retail-alert">
                                            <Icon name="Basket" size={16} />
                                            <span>Scan a product to begin. Items and prices are confirmed by the server before checkout.</span>
                                        </div>
                                    )}
                                </div>
                            </div>
                        </div>
                        <div className="retail-panel-footer">
                            <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                                <label className="block">
                                    <span className="form-label">Discount code</span>
                                    <select
                                        className="form-input w-full"
                                        value={discountCode}
                                        onChange={(event) => { resetCheckoutIdentity(); setDiscountCode(event.target.value); }}
                                        aria-label="Discount code"
                                    >
                                        <option value="">No discount</option>
                                        {activeDiscounts.map((row) => (
                                            <option key={text(row.id) || text(row.code)} value={text(row.code)}>
                                                {text(row.code)}
                                                {text(row.kind) === 'PERCENT' ? ` · ${text(row.value)}% off` : ''}
                                            </option>
                                        ))}
                                    </select>
                                </label>
                                <label className="block">
                                    <span className="form-label">Notes</span>
                                    <input className="form-input w-full" value={notes} onChange={(event) => { resetCheckoutIdentity(); setNotes(event.target.value); }} placeholder="Optional" />
                                </label>
                            </div>
                            <div className="retail-summary-list mt-4">
                                <div className="retail-summary-row"><span>Subtotal</span><strong>{money(preview?.subtotal)}</strong></div>
                                <div className="retail-summary-row"><span>Discount</span><strong>{money(preview?.discount)}</strong></div>
                                <div className="retail-total-row"><span>Amount to charge</span><strong>{money(previewTotal)}</strong></div>
                            </div>
                            {priceChanged && (
                                <div className="retail-alert retail-alert-warning mt-3">
                                    <Icon name="Warning" size={16} />
                                    <span>Server prices changed. Confirm again to charge the updated total.</span>
                                </div>
                            )}
                            <button
                                ref={checkoutButtonRef}
                                type="button"
                                className="btn-primary w-full mt-4"
                                disabled={busy || previewLoading || !canCheckout}
                                onClick={() => void checkout()}
                            >
                                <Icon name={priceChanged ? 'ArrowClockwise' : 'Check'} size={18} className="mr-2" />
                                {priceChanged ? 'Confirm new price' : 'Checkout card'}
                            </button>
                            <p className="retail-shortcut-hint mt-2 text-right">Press F2 to checkout</p>
                        </div>
                    </section>
                </div>
            </div>

            {checkoutAlert && (
                <div
                    className="modal-backdrop checkout-alert-backdrop"
                    role="presentation"
                    onClick={(event) => { if (event.target === event.currentTarget) closeCheckoutAlert(); }}
                >
                    <div
                        className="modal-card checkout-alert-modal"
                        role="alertdialog"
                        aria-modal="true"
                        aria-labelledby="checkout-alert-title"
                        aria-describedby="checkout-alert-body"
                    >
                        <div className="checkout-alert-icon"><Icon name="WarningCircle" size={26} /></div>
                        <h2 id="checkout-alert-title">Not enough Pocket Money</h2>
                        <p id="checkout-alert-body">{checkoutAlert}</p>
                        <div className="checkout-alert-note">
                            Top up the student wallet, then try this checkout again. Your basket is still here.
                        </div>
                        <div className="checkout-alert-actions">
                            <button type="button" className="btn-outline" onClick={closeCheckoutAlert}>Close</button>
                            <button
                                type="button"
                                className="btn-primary"
                                onClick={() => {
                                    closeCheckoutAlert();
                                    navigate('/pocket-money');
                                }}
                            >
                                <Icon name="Wallet" size={16} className="mr-2" /> Open Pocket Money
                            </button>
                        </div>
                    </div>
                </div>
            )}

            {scanOpen && (
                <div className="modal-backdrop" role="presentation" onClick={(event) => { if (event.target === event.currentTarget) closeScan(); }}>
                    <div className="modal-card retail-modal-card scan-modal-card" role="dialog" aria-modal="true" aria-label="Scan barcode">
                        <div className="retail-modal-header">
                            <h2 className="retail-panel-title">
                                <span className="icon-tile"><Icon name="Barcode" size={18} /></span>
                                Scan barcode
                            </h2>
                            <button type="button" className="modal-close" onClick={closeScan} aria-label="Close scanner"><Icon name="X" size={18} /></button>
                        </div>
                        <div className="retail-modal-body">
                            <video
                                ref={videoRef}
                                className="scan-video"
                                autoPlay
                                playsInline
                                muted
                                aria-label="Camera barcode preview"
                            />
                            <p className="retail-scan-note">
                                <Icon name="Info" size={14} />
                                <span>{scanNote}</span>
                            </p>
                            <div className="retail-manual-scan">
                                <input
                                    className="form-input"
                                    value={scanCode}
                                    onChange={(event) => { setScanCode(event.target.value); setScanError(''); }}
                                    onKeyDown={(event) => {
                                        if (event.key === 'Enter') {
                                            event.preventDefault();
                                            resolveCode(scanCode);
                                        }
                                    }}
                                    placeholder="Enter SKU or barcode"
                                    aria-label="Barcode or SKU code"
                                />
                                <button type="button" className="btn-primary" onClick={() => resolveCode(scanCode)}>
                                    <Icon name="Barcode" size={16} className="mr-2" /> Use code
                                </button>
                            </div>
                            {scanError && (
                                <p className="retail-scan-error" role="alert">
                                    <Icon name="Warning" size={14} />
                                    <span>{scanError}</span>
                                </p>
                            )}
                        </div>
                        <div className="retail-modal-footer">
                            <button type="button" className="btn-outline" onClick={closeScan}>Close</button>
                        </div>
                    </div>
                </div>
            )}

            {receipt && (
                <div className="modal-backdrop receipt-modal-backdrop" role="presentation" onClick={(event) => { if (event.target === event.currentTarget) closeReceipt(); }}>
                    <div className="modal-card retail-modal-card receipt-modal-card" role="dialog" aria-modal="true" aria-label="Sale receipt">
                        <div className="retail-modal-header receipt-modal-header">
                            <h2 className="receipt-modal-title">
                                Receipt {text(receipt.receiptNo ?? receipt.reference) || 'Sale'}
                            </h2>
                            <button type="button" className="modal-close" onClick={closeReceipt} aria-label="Close receipt"><Icon name="X" size={18} /></button>
                        </div>
                        <div className="retail-modal-body receipt-modal-body">
                            <div className="receipt-paper">
                                <div className="receipt-logo"><Icon name="GraduationCap" size={34} /></div>
                                <div className="receipt-shop">Skulify</div>
                                <div className="receipt-contact">{text(receipt.schoolName) || 'School store'}</div>
                                <div className="receipt-contact">
                                    School store{text(receipt.merchantCode) ? ` · ${text(receipt.merchantCode)}` : ''}
                                </div>
                                <div className="receipt-date">{slipDate(receipt.createdAt)}</div>
                                <div className="receipt-title">SALES RECEIPT</div>
                                <div className="receipt-rule dash" />

                                <div className="receipt-meta-row"><span>Receipt No:</span><strong>{text(receipt.receiptNo ?? receipt.reference) || '—'}</strong></div>
                                <div className="receipt-meta-row"><span>Student:</span><strong>{text(receipt.studentName) || studentName(students.find((row) => text(row.id) === text(receipt.studentId)))}</strong></div>
                                <div className="receipt-meta-row"><span>Card:</span><strong>{text(receipt.cardUid ?? receipt.uid) || '—'}</strong></div>
                                <div className="receipt-meta-row"><span>Terminal:</span><strong>{text(receipt.terminalCode) || '—'}</strong></div>
                                {text(receipt.cashier) && <div className="receipt-meta-row"><span>Served by:</span><strong>{text(receipt.cashier)}</strong></div>}
                                <div className="receipt-rule dash" />

                                {receiptLines.map((line, index) => (
                                    <div className="receipt-item" key={text(line.saleItemId ?? line.id ?? line.sku) || index}>
                                        <div className="receipt-item-name">{text(line.name) || 'Product'}</div>
                                        <div className="receipt-item-qty">{text(line.quantity)} each x {slipMoney(line.unitPrice)}</div>
                                        <div className="receipt-item-total">{slipMoney(line.lineTotal)}</div>
                                        <div className="receipt-rule dot" />
                                    </div>
                                ))}
                                {receiptLines.length === 0 && (
                                    <div className="receipt-empty">
                                        <Icon name="Receipt" size={20} />
                                        <span>No line items on this receipt.</span>
                                    </div>
                                )}

                                <div className="receipt-rule dash" />
                                <div className="receipt-total-row"><span>Subtotal</span><strong>{slipMoney(receipt.subtotal)}</strong></div>
                                {num(receipt.discount) > 0 && (
                                    <div className="receipt-total-row"><span>-Discount</span><strong>{slipMoney(receipt.discount)}</strong></div>
                                )}
                                <div className="receipt-rule dots" />
                                <div className="receipt-total-row grand"><span>TOTAL TZS</span><strong>{slipMoney(receipt.total ?? receipt.amount)}</strong></div>
                                <div className="receipt-rule dots" />
                                <div className="receipt-total-row"><span>Payment</span><strong>{text(receipt.paymentMethod) || 'Pocket money card'}</strong></div>
                                {receipt.balanceAfter !== undefined && receipt.balanceAfter !== null && (
                                    <div className="receipt-total-row"><span>Balance after</span><strong>TZS {slipMoney(receipt.balanceAfter)}</strong></div>
                                )}
                                <div className="receipt-rule dash" />
                                <div className="receipt-thanks">Thank you for your business!</div>
                                <div className="receipt-powered">Powered by Skulify</div>
                            </div>
                        </div>
                        <div className="retail-modal-footer receipt-modal-footer">
                            <button type="button" className="btn-outline" onClick={closeReceipt}>Close</button>
                            <button
                                type="button"
                                className="btn-outline"
                                disabled={!text(receipt.id) || ['CANCELLED', 'REFUNDED', 'RETURNED'].includes(text(receipt.status))}
                                onClick={() => {
                                    const sale = receipt;
                                    setReceipt(null);
                                    openReturn(sale);
                                }}
                            >
                                <Icon name="ArrowCounterClockwise" size={16} className="mr-2" /> Return items
                            </button>
                            <button
                                type="button"
                                className="btn-outline"
                                disabled={!text(receipt.id)}
                                onClick={() => void retailApi.previewReceipt(text(receipt.id)).catch((reason) => setError(message(reason)))}
                            >
                                <Icon name="Eye" size={16} className="mr-2" /> Preview receipt
                            </button>
                            <button
                                type="button"
                                className="btn-outline"
                                disabled={!text(receipt.id)}
                                onClick={() => void retailApi.downloadReceipt(text(receipt.id)).catch((reason) => setError(message(reason)))}
                            >
                                <Icon name="DownloadSimple" size={16} className="mr-2" /> Download receipt
                            </button>
                            <button
                                type="button"
                                className="btn-primary"
                                disabled={!text(receipt.id)}
                                onClick={() => void retailApi.printReceipt(text(receipt.id)).catch((reason) => setError(message(reason)))}
                            >
                                <Icon name="Receipt" size={16} className="mr-2" /> Print receipt
                            </button>
                        </div>
                    </div>
                </div>
            )}

            {returnSale && (
                <div className="modal-backdrop" role="presentation" onClick={(event) => { if (event.target === event.currentTarget) closeReturn(); }}>
                    <div className="modal-card retail-modal-card" role="dialog" aria-modal="true" aria-label="Return items">
                        <div className="retail-modal-header">
                            <h2 className="retail-panel-title">
                                <span className="icon-tile"><Icon name="ArrowCounterClockwise" size={18} /></span>
                                Return · {text(returnSale.receiptNo ?? returnSale.reference) || 'Sale'}
                            </h2>
                            <button type="button" className="modal-close" onClick={closeReturn} aria-label="Close return"><Icon name="X" size={18} /></button>
                        </div>
                        <div className="retail-modal-body">
                            <div className="re-table-wrap">
                                <table className="re-table">
                                    <thead>
                                        <tr>
                                            <th><span className="table-col"><TableIcon label="Item" /><span>Item</span></span></th>
                                            <th><span className="table-col"><TableIcon label="Sold" /><span>Sold</span></span></th>
                                            <th><span className="table-col"><TableIcon label="Quantity" /><span>Return qty</span></span></th>
                                            <th><span className="table-col"><TableIcon label="Disposition" /><span>Disposition</span></span></th>
                                        </tr>
                                    </thead>
                                    <tbody>
                                        {returnLines.map((line, index) => {
                                            const lineId = text(line.saleItemId ?? line.id);
                                            return (
                                                <tr key={lineId || index}>
                                                    <td><div className="table-cell-content"><TableIcon label="Item" value={line.name} /><span className="min-w-0">{text(line.name) || text(line.sku)}</span></div></td>
                                                    <td><div className="table-cell-content"><TableIcon label="Sold" value={line.quantity} /><span className="min-w-0">{text(line.quantity)}</span></div></td>
                                                    <td>
                                                        <div className="table-cell-content">
                                                            <TableIcon label="Quantity" />
                                                            <input className="form-input" type="number" min="0" max={num(line.quantity) || undefined} value={returnQuantities[lineId] ?? '0'} onChange={(event) => setReturnQuantities((current) => ({ ...current, [lineId]: event.target.value }))} aria-label={`Return quantity for ${text(line.name)}`} style={{ width: 90 }} />
                                                        </div>
                                                    </td>
                                                    <td>
                                                        <div className="table-cell-content">
                                                            <TableIcon label="Disposition" value={returnDispositions[lineId]} />
                                                            <select className="form-input" value={returnDispositions[lineId] ?? 'RESTOCK'} onChange={(event) => setReturnDispositions((current) => ({ ...current, [lineId]: event.target.value }))} aria-label={`Disposition for ${text(line.name)}`}>
                                                                <option value="RESTOCK">Restock</option>
                                                                <option value="WRITE_OFF">Write off</option>
                                                            </select>
                                                        </div>
                                                    </td>
                                                </tr>
                                            );
                                        })}
                                        {returnLines.length === 0 && (
                                            <TableEmptyState colSpan={4} icon="Receipt" message="Sale lines are not available for this sale." />
                                        )}
                                    </tbody>
                                </table>
                            </div>
                            <label className="block mt-4">
                                <span className="form-label">Reason</span>
                                <input className="form-input w-full" value={returnReason} onChange={(event) => setReturnReason(event.target.value)} placeholder="e.g. Wrong item" />
                            </label>
                        </div>
                        <div className="retail-modal-footer">
                            <button type="button" className="btn-outline" onClick={closeReturn}>Cancel</button>
                            <button type="button" className="btn-primary" disabled={busy} onClick={() => void submitReturn()}>
                                <Icon name="ArrowCounterClockwise" size={16} className="mr-2" /> Confirm return
                            </button>
                        </div>
                    </div>
                </div>
            )}
        </Layout>
    );
}

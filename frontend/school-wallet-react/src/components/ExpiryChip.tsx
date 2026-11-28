import Icon from './Icon';
import { text } from './ModuleUi';

type ExpiryChipProps = {
    expiryDate: string;
    quantity?: number;
    label?: string;
};

/** Compact, flat expiry badge shared by the retail screens. */
export default function ExpiryChip({ expiryDate, quantity, label }: ExpiryChipProps) {
    const date = text(expiryDate);
    const days = date ? Math.ceil((new Date(date).getTime() - Date.now()) / 86_400_000) : null;
    let tone = 'neutral';
    let copy = 'No expiry';

    if (days !== null && Number.isNaN(days)) {
        copy = 'No expiry';
    } else if (days !== null && days < 0) {
        tone = 'danger';
        copy = 'Expired';
    } else if (days !== null && days <= 7) {
        tone = 'danger';
        copy = `Expires in ${days}d`;
    } else if (days !== null && days <= 30) {
        tone = 'warning';
        copy = `Expires in ${days}d`;
    } else if (days !== null && days <= 90) {
        tone = 'info';
        copy = `Expires in ${days}d`;
    } else if (days !== null) {
        copy = `Expires ${date}`;
    }

    return (
        <span className={`expiry-chip expiry-chip-${tone}`}>
            <Icon name={tone === 'danger' ? 'Warning' : 'Hourglass'} size={12} />
            <span>{label ? `${label} · ` : ''}{copy}</span>
            {quantity !== undefined && quantity > 0 && (
                <span className="expiry-chip-qty">{quantity} left</span>
            )}
        </span>
    );
}
